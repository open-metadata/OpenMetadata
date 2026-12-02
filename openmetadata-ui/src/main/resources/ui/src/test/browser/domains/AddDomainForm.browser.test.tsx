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
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

/** Opens the Add Domain drawer on an empty Domains page; returns the creates it sent. */
const openAddDomain = async () => {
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

      return HttpResponse.json({ code: 400 }, { status: 400 });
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
      'Name must contain only letters, numbers, underscores, hyphens, periods, parenthesis, and ampersands.',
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
});
