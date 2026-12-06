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
 * A domain's custom property: a value set on its Custom Properties tab is sent
 * in the domain's `extension`, and is shown again after a reload.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  expectCardShows,
  setValue,
} from '../custom-properties/customPropertyEditors';
import { propertyOf, serveEntityType } from '../fixtures/customProperties';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;
const PROPERTY = propertyOf('string');
const VALUE = 'Test Domain Property Value';

const openCustomProperties = async () => {
  await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
  const tab = page.getByTestId('custom_properties');

  await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(tab);
  const card = page.getByTestId(`custom-property-${PROPERTY.name}-card`);

  await expect.element(card).toBeVisible();

  await networkIdle();

  return card;
};

describe('Domain custom property', suiteTimeout(150_000), () => {
  test('a value set on a domain is sent in its extension and kept after a reload', async () => {
    serveEntityType('domain', [PROPERTY]);
    const server = serveEntity('domains', DOMAIN);
    worker.use(
      http.get('/api/v1/search/query', () =>
        HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
      )
    );

    await setValue(await openCustomProperties(), PROPERTY, VALUE);

    expect(server.patches).toEqual([
      [
        expect.objectContaining({
          path: '/extension',
          value: { [PROPERTY.name]: VALUE },
        }),
      ],
    ]);

    await cleanup();
    const card = await openCustomProperties();

    await expectCardShows(card, 'string', VALUE);
  });
});
