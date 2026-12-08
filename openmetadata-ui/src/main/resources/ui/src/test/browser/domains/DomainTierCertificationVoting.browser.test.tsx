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

/**
 * Tier, certification and votes on a domain and a data product page:
 * playwright/e2e/Features/DomainTierCertificationVoting.spec.ts. An admin
 * sets, replaces and clears each and votes up then down; a user who may
 * only view sees no tier or certification edit control.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  EntityLike,
  servePickers,
  tagFqns,
  upVoteThenDownVote,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { CERTIFICATIONS } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const PAGES = [
  {
    label: 'Domain',
    endpoint: 'domains',
    entity: DOMAINS[0] as EntityLike,
    url: `/domain/${DOMAINS[0].fullyQualifiedName}`,
  },
  {
    label: 'DataProduct',
    endpoint: 'dataProducts',
    entity: DATA_PRODUCTS[0] as EntityLike,
    url: `/dataProduct/${DATA_PRODUCTS[0].fullyQualifiedName}`,
  },
];

type Page_ = (typeof PAGES)[number];

const viewOnlyAccess = ({ params }: { params: Record<string, unknown> }) =>
  HttpResponse.json({
    resource: params.type,
    permissions: Object.values(Operation).map((operation) => ({
      operation,
      access: operation.startsWith('View') ? 'allow' : 'deny',
    })),
  });

/**
 * Only the View operations allowed, as for a view-only user. A domain page
 * asks for its permissions by id, a data product's by name.
 */
const viewOnly = () =>
  worker.use(
    http.get('/api/v1/permissions/:type/name/:fqn', viewOnlyAccess),
    http.get('/api/v1/permissions/:type/:id', viewOnlyAccess)
  );

let searches: URLSearchParams[] = [];

const menu = () => page.getByTestId('drop-down-menu');

/**
 * A domain's and a data product's widgets start from an Add control
 * (`add-tier`), not the edit one data assets show.
 */
const setReplaceClearTier = async (server: EntityServer<EntityLike>) => {
  for (const [control, tier] of [
    ['add-tier', 'Tier1'],
    ['edit-tier', 'Tier3'],
  ]) {
    await userEvent.click(page.getByTestId(control));
    await userEvent.click(menu().getByTestId(`Tier.${tier}`));

    await expect
      .poll(() => tagFqns(server.current()))
      .toEqual([`Tier.${tier}`]);
    await expect.element(page.getByTestId('Tier')).toHaveTextContent(tier);
  }

  await userEvent.click(page.getByTestId('edit-tier'));
  await userEvent.click(menu().getByTestId('clear-filter-btn'));

  await expect.poll(() => tagFqns(server.current())).toEqual([]);
  await expect.element(page.getByTestId('add-tier')).toBeVisible();
  expect(server.patches).toHaveLength(3);
};

const setReplaceClearCertification = async (
  server: EntityServer<EntityLike>
) => {
  const certified = () => server.current().certification?.tagLabel.tagFQN;

  for (const [control, certification] of [
    ['add-certification', CERTIFICATIONS[2]],
    ['edit-certification', CERTIFICATIONS[1]],
  ] as const) {
    await userEvent.click(page.getByTestId(control));
    await userEvent.fill(
      menu().getByTestId('search-input'),
      certification.name
    );

    // Wait for the debounced search so it cannot land in the next test.
    await expect
      .poll(() =>
        searches.some((q) => q.get('q')?.includes(certification.name))
      )
      .toBe(true);

    await userEvent.click(
      menu().getByTestId(certification.fullyQualifiedName ?? '')
    );

    await expect.poll(certified).toBe(certification.fullyQualifiedName);
    await expect
      .element(page.getByTestId('certification-label'))
      .toHaveTextContent(certification.displayName ?? '');
  }

  await userEvent.click(page.getByTestId('edit-certification'));
  await userEvent.click(menu().getByTestId('clear-filter-btn'));

  await expect.poll(certified).toBeUndefined();
  await expect.element(page.getByTestId('add-certification')).toBeVisible();
  expect(server.patches).toHaveLength(3);
};

const open = async (p: Page_) => {
  searches = servePickers();
  const server = serveEntity(p.endpoint, p.entity) as EntityServer<EntityLike>;
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: p.entity.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    )
  );
  await renderApp(p.url);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(p.entity.name);

  await networkIdle();

  return server;
};

describe(
  'Tier, certification and votes on domains and data products',
  suiteTimeout(150_000),
  () => {
    test.each(PAGES)('$label: tier is set, replaced and cleared', async (p) => {
      const server = await open(p);

      await setReplaceClearTier(server);
    });

    test.each(PAGES)(
      '$label: certification is set, replaced and cleared',
      async (p) => {
        const server = await open(p);

        await setReplaceClearCertification(server);
      }
    );

    test.each(PAGES)('$label: up vote then down vote', async (p) => {
      const server = await open(p);

      await upVoteThenDownVote(server);
    });

    test.each(PAGES)(
      '$label: a view-only user gets no tier or certification edit',
      async (p) => {
        viewOnly();
        await open(p);

        // The fixtures carry no tier or certification, so an editor would get
        // the Add controls; the widgets themselves still render for a viewer.
        await expect.element(page.getByTestId('tier')).toBeVisible();
        await expect.element(page.getByTestId('certification')).toBeVisible();

        for (const control of [
          'add-tier',
          'edit-tier',
          'add-certification',
          'edit-certification',
        ]) {
          await expect
            .element(page.getByTestId(control))
            .not.toBeInTheDocument();
        }
      }
    );
  }
);
