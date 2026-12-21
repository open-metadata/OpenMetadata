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
 * The two pickers of a Reference property in the Add property modal: an entity
 * type, then a user found by search that answers only after the typing is done.
 *
 * On a short screen the pickers sit at the clipped edge of the modal's scrolling
 * body. react-aria closes a combobox list when a container around it scrolls, so
 * a picker used while half hidden loses its list (GlossaryTermProperties.spec.ts
 * failed this way in the merge queue). Each picker is scrolled fully into view
 * before it is used, as a user would do.
 */
import { delay, http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import GlossaryTermPropertyModal from '../../../components/governance/glossary/GlossaryTermProperties/GlossaryTermPropertyModal';
import { GlossaryTermWithProperties } from '../../../utils/governance/glossary/GlossaryTermProperties.types';
import { worker } from '../msw';
import { renderWithApp } from '../renderWithApp';

const TERM: GlossaryTermWithProperties = {
  id: 'b1c4b7a2-2d8e-4f4e-9b9a-3f1f6c0d5e11',
  name: 'Customer',
  fullyQualifiedName: 'Business.Customer',
  propertyDefinitions: [],
  effectiveProperties: [],
};

const userHit = (name: string) => ({
  _source: {
    id: `user-${name}`,
    name,
    displayName: name,
    fullyQualifiedName: name,
    type: 'user',
  },
});

// Search answers after the typing is done, as it does on a busy server.
const serveUserSearch = () => {
  const queries: string[] = [];
  worker.use(
    http.get('/api/v1/search/query', async ({ request }) => {
      const query = new URL(request.url).searchParams.get('q') ?? '';
      queries.push(query);
      await delay(600);
      // A focus response can arrive before the debounced search starts.
      // Only the completed search should make the target selectable.
      const names = query === '*admin*' ? ['admin'] : ['aaron', 'bob'];

      return HttpResponse.json({
        hits: { total: { value: names.length }, hits: names.map(userHit) },
        aggregations: {},
      });
    })
  );

  return queries;
};

// Two frames let the scroll event fire before the picker opens.
const reveal = async (testId: string) => {
  page.getByTestId(testId).element().scrollIntoView({ block: 'center' });
  await new Promise((resolve) =>
    requestAnimationFrame(() => requestAnimationFrame(resolve))
  );
};

const openReferenceProperty = async () => {
  renderWithApp(
    <GlossaryTermPropertyModal
      canEditValues
      mode="new"
      owner={TERM}
      onClose={() => undefined}
    />,
    { url: '/property', path: '/property' }
  );
  await page.getByTestId('property-name-input').fill('Contact');
  await page.getByTestId('property-type-option-entityReference').click();
};

describe('Glossary term property pickers in a scrolling modal', () => {
  afterEach(async () => {
    await page.viewport(1440, 900);
  });

  test('picks an entity type and a user found by search on a short screen', async () => {
    await page.viewport(1280, 480);
    const queries = serveUserSearch();
    await openReferenceProperty();

    await reveal('property-entity-types-input');
    await page
      .getByTestId('property-entity-types-input')
      .getByRole('combobox')
      .click();
    await page.getByRole('option', { name: 'User', exact: true }).click();
    await userEvent.keyboard('{Escape}');

    await expect
      .element(
        page.getByTestId('property-entity-types-input').getByText('User')
      )
      .toBeVisible();

    await reveal('property-value-input');
    await page
      .getByTestId('property-value-input')
      .getByRole('combobox')
      .click();
    await userEvent.keyboard('admin');
    const admin = page.getByRole('option', { name: 'admin', exact: true });

    await expect.element(admin).toBeVisible();

    await admin.click();

    await expect
      .element(page.getByTestId('property-value-input').getByText('admin'))
      .toBeVisible();
    expect(queries).toContain('*admin*');
  });
});
