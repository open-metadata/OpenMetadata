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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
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
import { closeToastsAfterEach, renderWithToasts } from '../session';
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
  await renderWithToasts(`/domain/${domain.fullyQualifiedName}`, user);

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
  closeToastsAfterEach();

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

    // BlockEditor applies the current description on a timer after it mounts.
    // A fill that selects the still-empty editor first ends up typing after
    // it ("Domain 1test description") once the timer fires.
    await expect.element(editor).toHaveTextContent(owned.description);

    await userEvent.fill(editor, 'test description');
    // The content and editable-state timers can still land during that fill and
    // leave the old text in front of the new; refill only when it did not stick.
    if (editor.element().textContent !== 'test description') {
      await userEvent.fill(editor, 'test description');
    }

    await expect.element(editor).toHaveTextContent(/^test description$/);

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
