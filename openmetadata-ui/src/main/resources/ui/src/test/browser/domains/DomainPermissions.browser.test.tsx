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
 * What a domain's permissions show: a Data Consumer who owns a domain gets
 * its management controls, one who does not gets none of them, and an asset
 * the reader's domain rules deny shows the permission placeholder instead of
 * the page. A role that allows or denies the edit operations shows or hides
 * a domain's and a data product's edit controls
 * (playwright/e2e/Features/Permissions/DomainPermissions.spec.ts and
 * DataProductPermissions.spec.ts). Which rule allows or denies is the
 * server's: DomainIsolationIT, MultiDomainHasDomainIT and
 * QueryVisibilityPolicyIT.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { Operation } from '../../../generated/entity/policies/policy';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { propertyOf, serveEntityType } from '../fixtures/customProperties';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { DATA_CONSUMER, Persona, servePersona } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;
const { user } = DATA_CONSUMER;

const openAsDataConsumer = async (domain: Domain) => {
  servePersona(DATA_CONSUMER, () => domain);
  serveEntity('domains', domain);
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    )
  );
  await renderApp(`/domain/${domain.fullyQualifiedName}`, user);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(domain.name);

  await networkIdle();
};

// A Data Consumer's role already edits tags, glossary terms and experts;
// ownership adds these.
const ownerControls = () => [
  page.getByTestId('domain-details-add-button'),
  page.getByTestId('edit-owner'),
];

describe('Domain permissions', suiteTimeout(150_000), () => {
  test('a Data Consumer who owns the domain can manage it', async () => {
    await openAsDataConsumer({
      ...DOMAIN,
      owners: [{ id: user.id, type: 'user', name: user.name }],
    });

    for (const control of [
      ...ownerControls(),
      page.getByTestId('domain-expert-name').getByTestId('Add'),
      page.getByTestId('tags-container').getByTestId('add-tag'),
      page.getByTestId('glossary-container').getByTestId('add-tag'),
      page.getByTestId('manage-button'),
    ]) {
      await expect.element(control).toBeVisible();
    }
  });

  test('a Data Consumer who does not own the domain cannot manage it', async () => {
    await openAsDataConsumer(DOMAIN);

    // The tag control renders once the page has the reader's permissions.
    await expect
      .element(page.getByTestId('tags-container').getByTestId('add-tag'))
      .toBeVisible();

    expect(ownerControls().map((control) => control.elements())).toEqual([
      [],
      [],
    ]);
  });

  test('an asset the reader’s domain rules deny shows the permission placeholder', async () => {
    const table = entityConfig('Table');
    const denied = {
      ...DATA_CONSUMER,
      denied: [Operation.ViewAll, Operation.ViewBasic],
    };
    servePickers();
    const server = serveEntity(table.endpoint, table.make());
    servePersona(denied, () => server.current());
    table.serveExtras(server);
    await renderApp(table.url, user);

    await expect
      .element(page.getByTestId('permission-error-placeholder'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('entity-header-title'))
      .not.toBeInTheDocument();
  });

  test('an asset the reader’s domain rules allow opens', async () => {
    await mountEntityPage(entityConfig('Table'), DATA_CONSUMER);

    await expect.element(page.getByTestId('entity-header-title')).toBeVisible();
    await expect
      .element(page.getByTestId('permission-error-placeholder'))
      .not.toBeInTheDocument();
  });
});

// The operations the specs' role allows or denies, on every resource.
const ROLE_OPERATIONS = [
  Operation.EditDescription,
  Operation.EditOwners,
  Operation.EditTags,
  Operation.Delete,
  Operation.EditDisplayName,
  Operation.Create,
  Operation.EditCustomFields,
];
const ALLOWING: Persona = {
  ...DATA_CONSUMER,
  allowed: [...DATA_CONSUMER.allowed, ...ROLE_OPERATIONS],
};
const DENYING: Persona = { ...DATA_CONSUMER, denied: ROLE_OPERATIONS };

const openWithRole = async (
  persona: Persona,
  kind: 'domain' | 'dataProduct'
) => {
  queryClient.clear();
  const entity = kind === 'domain' ? DOMAIN : DATA_PRODUCTS[0];
  servePersona(persona);
  serveEntity(kind === 'domain' ? 'domains' : 'dataProducts', entity);
  serveEntityType(kind, [propertyOf('string')]);
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: entity.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    )
  );
  await renderApp(`/${kind}/${entity.fullyQualifiedName}`, persona.user);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(entity.name);

  await networkIdle();
};

const editControls = () => [
  page.getByTestId('edit-description'),
  page.getByTestId('tags-container').getByTestId('add-tag'),
  page.getByTestId('add-owner').or(page.getByTestId('edit-owner')),
];

const customPropertyEditIcons = () =>
  page.getByTestId('custom-properties-widget').getByTestId('edit-icon');

const manageMenuItems = async () => {
  await userEvent.click(page.getByTestId('manage-button'));

  return [page.getByTestId('delete-button'), page.getByTestId('rename-button')];
};

describe.each([
  ['domain', 'Domain'],
  ['dataProduct', 'Data product'],
] as const)('%s edit controls follow the role', (kind, label) => {
  test(
    `${label}: a role allowing the edit operations shows them`,
    suiteTimeout(150_000),
    async () => {
      await openWithRole(ALLOWING, kind);

      for (const control of editControls()) {
        await expect.element(control.first()).toBeVisible();
      }
      if (kind === 'domain') {
        await expect
          .poll(() => customPropertyEditIcons().elements().length)
          .toBeGreaterThan(0);
      }
      for (const item of await manageMenuItems()) {
        await expect.element(item).toBeVisible();
      }
    }
  );

  test(
    `${label}: a role denying the edit operations hides them`,
    suiteTimeout(150_000),
    async () => {
      await openWithRole(DENYING, kind);

      // Viewing is still allowed, so the page's custom properties render.
      await expect
        .element(page.getByTestId('custom-properties-widget'))
        .toBeVisible();

      expect(
        [...editControls(), customPropertyEditIcons()].map(
          (control) => control.elements().length
        )
      ).toEqual([0, 0, 0, 0]);

      // A domain hides the whole menu; a data product keeps it, without
      // delete or rename.
      if (kind === 'domain') {
        await expect
          .element(page.getByTestId('manage-button'))
          .not.toBeInTheDocument();
      } else {
        await expect.element(page.getByTestId('manage-button')).toBeVisible();

        const items = await manageMenuItems();

        expect(items.map((item) => item.elements().length)).toEqual([0, 0]);
      }
    }
  );
});
