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
 * the page. Which rule allows or denies is the server's: DomainIsolationIT,
 * MultiDomainHasDomainIT and QueryVisibilityPolicyIT.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  entityConfig,
  mountEntityPage,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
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
