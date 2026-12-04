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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

/**
 * Opens the Add Domain drawer on an empty Domains page; the server answers a
 * create with `status`. Returns the creates it sent.
 */
const openAddDomain = async (status = 400) => {
  const creates: unknown[] = [];
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    http.get('/api/v1/search/aggregate', () =>
      HttpResponse.json({ aggregations: {} })
    ),
    // No intake form or custom properties configured for domains.
    http.get('/api/v1/governance/intakeForms/entityType/domain', () =>
      HttpResponse.json({ code: 404 }, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/domain/customProperties', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/domains', async ({ request }) => {
      creates.push(await request.json());

      return HttpResponse.json(
        { code: status, message: 'Entity already exists' },
        { status }
      );
    })
  );
  await renderApp('/domain');
  const add = page.getByTestId('add-domain');

  await expect.element(add, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(add);

  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent('Add Domain');
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);

  return creates;
};

const field = (name: string) => page.getByCSS(`[id="root/${name}"]`);

const save = () => userEvent.click(page.getByRole('button', { name: 'Save' }));

describe('The Add Domain form', suiteTimeout(150_000), () => {
  test.each([
    [
      'a name with special characters',
      { name: 'Invalid::Name', displayName: 'Test Domain' },
      'Name cannot contain double colons (::), greater-than (>), double quotes ("), or control characters.',
    ],
    [
      'a name over 128 characters',
      { name: 'a'.repeat(150) },
      'Name size must be between 1 and 128',
    ],
    [
      'no description',
      { name: 'ValidName', displayName: 'Valid Display Name' },
      'Description is required',
    ],
  ])('rejects %s without sending it', async (_, values, error) => {
    const creates = await openAddDomain();
    for (const [name, value] of Object.entries(values)) {
      await userEvent.fill(field(name), value);
    }
    await save();

    await expect.element(page.getByText(error)).toBeVisible();

    await networkIdle();

    expect(creates).toEqual([]);
  });

  test('keeps the whitespace typed into the description', async () => {
    await openAddDomain();
    const description = page
      .getByTestId('add-domain-form')
      .getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.click(description);
    await userEvent.keyboard('hello world ');

    await expect
      .poll(() => description.element().textContent)
      .toBe('hello world ');
  });

  test('a name the server already has is shown on the name field', async () => {
    const creates = await openAddDomain(409);
    const form = page.getByTestId('add-domain-form');
    await userEvent.fill(field('name'), 'PW_Existing_Domain');
    const description = form.getByCSS(
      '.om-block-editor[contenteditable="true"]'
    );
    await userEvent.click(description);
    await userEvent.keyboard('Test description');
    await userEvent.click(form.getByTestId('domainType').getByRole('button'));
    await userEvent.click(
      page.getByRole('option', { name: 'Aggregate', exact: true })
    );
    await save();

    await expect
      .element(form.getByText('Domain with this name already exists.'))
      .toBeVisible();
    await expect.element(form).toBeVisible();

    expect(creates).toEqual([
      expect.objectContaining({
        name: 'PW_Existing_Domain',
        domainType: 'Aggregate',
      }),
    ]);
  });

  test('the slash, mention and hashtag popups insert into the description', async () => {
    await openAddDomain();
    const hit = (source: Record<string, string>) => ({
      _id: source.id,
      _index: source.entityType,
      _source: source,
    });
    // Mentions search users and teams; hashtags search data assets.
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const source = (params.get('index') ?? '').includes('user')
          ? {
              id: '0a8f0c1e-0000-4000-8000-000000000001',
              name: 'admin',
              displayName: 'admin',
              fullyQualifiedName: 'admin',
              entityType: 'user',
            }
          : {
              id: '0a8f0c1e-0000-4000-8000-000000000002',
              name: 'pw_orders',
              displayName: 'pw_orders',
              fullyQualifiedName: 'svc.db.schema.pw_orders',
              entityType: 'table',
            };

        return HttpResponse.json({
          hits: { total: { value: 1 }, hits: [hit(source)] },
        });
      }),
      // The inserted mention's user card.
      http.get('/api/v1/users/name/:name', () =>
        HttpResponse.json({ ...ADMIN_USER, name: 'admin' })
      )
    );
    const description = page
      .getByTestId('add-domain-form')
      .getByCSS('.om-block-editor[contenteditable="true"]');
    await userEvent.click(description);

    // Each popup item is picked with Enter: a click moves focus out of the
    // editor, and under load the next keystrokes land before it returns.
    await userEvent.keyboard('@admin');

    await expect
      .element(page.getByCSS('.mention-item').getByText('admin'))
      .toBeVisible();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(description.getByCSS('a[data-type="mention"]'))
      .toBeVisible();

    await userEvent.keyboard(' #pw_orders');

    await expect
      .element(page.getByTestId('hash-mention-pw_orders'))
      .toBeVisible();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(description.getByCSS('a[data-type="hashtag"]'))
      .toBeVisible();

    // The image block goes last: it takes focus once inserted, and its upload
    // popover needs an attachment provider this drawer lacks, so nothing is
    // typed after it. The slash menu opens only at the start of a line.
    await userEvent.keyboard('{Enter}/image');

    await expect.element(page.getByCSS('#editor-command-Image')).toBeVisible();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(description.getByTestId('add-image-container'))
      .toBeVisible();
  });
});
