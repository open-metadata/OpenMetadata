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
 * A domain's details page: renaming it from the manage menu, the server
 * refusing a name another domain has, a domain without a description, and
 * its owner editing the description.
 * That the server applies the rename to its children is DomainResourceIT's job.
 */
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Domain } from '../../../generated/entity/domains/domain';
import { User } from '../../../generated/entity/teams/user';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;

const openDomain = async (domain: Domain = DOMAIN, user?: User) => {
  const server = serveEntity('domains', domain);
  // The tab counts (assets, data products, subdomains): none.
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    )
  );
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp(`/domain/${domain.fullyQualifiedName}`, user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(domain.name);

  await networkIdle();

  return server;
};

const openRename = async () => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('rename-button-title'));
  const dialog = page
    .getByRole('dialog')
    .filter({ hasNot: page.getByRole('menu') });

  await expect.element(dialog.getByCSS('#name')).toBeVisible();

  return dialog;
};

describe('Domain details header', suiteTimeout(150_000), () => {
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  test('renaming the display name sends it and shows it in the header', async () => {
    const server = await openDomain();

    const dialog = await openRename();
    await userEvent.fill(dialog.getByCSS('#displayName'), 'PW Domain Updated');
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW Domain Updated');

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/displayName', value: 'PW Domain Updated' }],
    ]);
  });

  test('a name another domain has is refused with an error', async () => {
    await openDomain();
    worker.use(
      http.patch('/api/v1/domains/:id', () =>
        HttpResponse.json(
          {
            code: 409,
            message: `Entity already exists: domain ${DOMAINS[1].name}`,
          },
          { status: 409 }
        )
      )
    );

    const dialog = await openRename();
    await userEvent.fill(dialog.getByCSS('#name'), DOMAINS[1].name);
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect.element(page.getByText(/already exists/i)).toBeVisible();
    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(DOMAIN.name);
  });

  test('a domain without a description opens', async () => {
    const { description: _description, ...domain } = DOMAIN;
    await openDomain(domain as Domain);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(DOMAIN.displayName ?? '');
  });

  test('its owner can edit the description', async () => {
    const { user } = DATA_CONSUMER;
    const owned = {
      ...DOMAIN,
      owners: [{ id: user.id, type: 'user', name: user.name }],
    };
    servePersona(DATA_CONSUMER, () => owned);
    const server = await openDomain(owned, user);

    await userEvent.click(page.getByTestId('edit-description'));
    const editor = page.getByCSS('.om-block-editor[contenteditable="true"]');

    await expect.element(editor).toBeVisible();

    await userEvent.fill(editor, 'test description');
    await userEvent.click(page.getByTestId('save'));

    await expect
      .element(page.getByCSS('.om-block-editor[contenteditable="false"]'))
      .toHaveTextContent('test description');

    expect(server.patches).toEqual([
      [
        {
          op: 'replace',
          path: '/description',
          value: '<p>test description</p>',
        },
      ],
    ]);
  });
});
