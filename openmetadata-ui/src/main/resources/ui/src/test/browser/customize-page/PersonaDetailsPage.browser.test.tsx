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
 * A persona's settings page: editing its description and display name,
 * removing a user and deleting it. What the server does with each write is
 * PersonaResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Persona } from '../../../generated/entity/teams/persona';
import { saveDescription } from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { PERSONA, serveDocStore } from './customizePage';

closeToastsAfterEach();

const MEMBER = {
  id: '9e450a00-0000-4000-8000-000000000101',
  type: 'user',
  name: 'pw_persona_member',
  fullyQualifiedName: 'pw_persona_member',
  displayName: 'PW Persona Member',
};

const openPersona = async (tab = 'users') => {
  serveDocStore(PERSONA);
  const server = serveEntity<Persona>('personas', {
    ...PERSONA,
    description: 'Persona description',
    users: [MEMBER],
  });
  // The Users tab lists the persona's users, each read in full.
  const user = { ...MEMBER, email: `${MEMBER.name}@open-metadata.org` };
  worker.use(
    http.get('/api/v1/users', () =>
      HttpResponse.json({ data: [user], paging: { total: 1 } })
    ),
    // The member, or the signed-in admin who made a change.
    http.get('/api/v1/users/:id', ({ params }) =>
      HttpResponse.json(params.id === MEMBER.id ? user : ADMIN_USER)
    ),
    http.get(`/api/v1/users/name/${MEMBER.name}`, () => HttpResponse.json(user))
  );
  await renderWithToasts(`/settings/persona/${PERSONA.name}#${tab}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(PERSONA.displayName ?? '');

  return server;
};

describe('Persona details page', suiteTimeout(300_000), () => {
  test('updates the description', async () => {
    const server = await openPersona();
    await saveDescription(
      page.getByTestId('edit-description'),
      'Updated description.'
    );

    await expect
      .poll(() => server.current().description)
      .toContain('Updated description.');
    await expect
      .element(
        page.getByTestId('viewer-container').getByTestId('markdown-parser')
      )
      .toHaveTextContent('Updated description.');
  });

  test('renames the display name, the name staying fixed', async () => {
    const server = await openPersona();
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(
      page
        .getByTestId('manage-dropdown-list-container')
        .getByTestId('rename-button')
    );
    const dialog = page.getByRole('dialog');

    await expect.element(dialog.getByCSS('#name')).toBeDisabled();

    await userEvent.fill(dialog.getByCSS('#displayName'), 'Test Persona');
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('Test Persona');

    expect(server.current()).toMatchObject({
      name: PERSONA.name,
      displayName: 'Test Persona',
    });
  });

  test('removes a user after confirming', async () => {
    const server = await openPersona();
    await userEvent.click(
      page
        .getByCSS(`[data-row-key="${MEMBER.name}"]`)
        .getByTestId('remove-user-btn')
    );
    const modal = page.getByTestId('remove-confirmation-modal');

    await expect
      .element(modal)
      .toHaveTextContent(`Are you sure you want to remove ${MEMBER.name}?`);

    await userEvent.click(modal.getByText('Confirm'));

    await expect.poll(() => server.current().users ?? []).toEqual([]);
  });

  test('deletes the persona and returns to the persona list', async () => {
    await openPersona();
    const deletes: string[] = [];
    worker.use(
      http.delete(`/api/v1/personas/${PERSONA.id}`, ({ request }) => {
        deletes.push(new URL(request.url).search);

        return HttpResponse.json(PERSONA);
      }),
      http.get('/api/v1/personas', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button-title'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .poll(() => deletes)
      .toEqual(['?hardDelete=true&recursive=false']);
    await expect.poll(currentUrl).toBe('/settings/persona');
  });
});
