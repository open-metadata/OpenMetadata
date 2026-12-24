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
 * The glossary term relation settings page: creating, editing and deleting a
 * custom relation type through its drawer, a duplicate name the server
 * refuses, system-defined types locked, and paging past one page. That the
 * server stores, refuses or deletes the type is RelationshipTypeResourceIT's
 * and RelationshipTypeDeleteGuardIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { CreateRelationshipType } from '../../../generated/api/data/createRelationshipType';
import {
  Category,
  PaletteKey,
  RelationshipType,
} from '../../../generated/entity/data/relationshipType';
import { openPicker } from '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const ROUTE = '/settings/governance/glossary-term-relations';

const typeOf = (
  name: string,
  i: number,
  systemDefined = false
): RelationshipType => ({
  id: uid('3b7d9e1f', i),
  name,
  displayName: name,
  fullyQualifiedName: name,
  description: '',
  category: systemDefined ? Category.Core : Category.Custom,
  characteristics: [],
  crossGlossaryAllowed: true,
  paletteKey: PaletteKey.Violet,
  rdfPredicate: `https://example.org/${name}`,
  systemDefined,
});

const BROADER = typeOf('broader', 1, true);
const CUSTOM = typeOf('pwRelCustom', 2);

/**
 * The relation types at `/api/v1/relationshipTypes`, answering the way
 * RelationshipTypeResource does: a name already taken (ignoring case) is a
 * 409, PUT updates the type by name, DELETE removes it. Returns what the page
 * sent.
 */
const serveRelationTypes = (initial: RelationshipType[]) => {
  let stored = [...initial];
  const sent = {
    posts: [] as CreateRelationshipType[],
    puts: [] as CreateRelationshipType[],
    deletes: [] as string[],
  };
  worker.use(
    http.get('/api/v1/relationshipTypes', () =>
      HttpResponse.json({
        data: stored,
        paging: { total: stored.length },
      })
    ),
    http.get('/api/v1/glossaryTerms/relationTypes/usage', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/relationshipTypes', async ({ request }) => {
      const body = (await request.json()) as CreateRelationshipType;
      sent.posts.push(body);
      if (
        stored.some((t) => t.name.toLowerCase() === body.name.toLowerCase())
      ) {
        return HttpResponse.json(
          { code: 409, message: 'Entity already exists' },
          { status: 409 }
        );
      }
      const created = {
        ...body,
        id: uid('3b7d9e2f', stored.length + 1),
        fullyQualifiedName: body.name,
        systemDefined: false,
      } as RelationshipType;
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.put('/api/v1/relationshipTypes', async ({ request }) => {
      const body = (await request.json()) as CreateRelationshipType;
      sent.puts.push(body);
      const existing = stored.find((t) => t.name === body.name);
      const updated = { ...existing, ...body } as RelationshipType;
      stored = stored.map((t) => (t.name === body.name ? updated : t));

      return HttpResponse.json(updated);
    }),
    http.delete('/api/v1/relationshipTypes/:id', ({ params, request }) => {
      sent.deletes.push(`${params.id}${new URL(request.url).search}`);
      stored = stored.filter((t) => t.id !== params.id);

      return HttpResponse.json({});
    })
  );

  return sent;
};

const table = () => page.getByTestId('relation-types-table');
const rows = () => table().getByCSS('tbody tr');
const drawer = () => page.getByTestId('relation-type-drawer');
const input = (testId: string) =>
  drawer().getByTestId(testId).getByRole('textbox');
const toast = (text: string | RegExp) =>
  expect.element(page.getByText(text).first()).toBeVisible();

const open = async (types: RelationshipType[]) => {
  const sent = serveRelationTypes(types);
  await renderWithToasts(ROUTE);

  await expect
    .element(table().getByTestId(`relation-name-${types[0].name}`), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return sent;
};

const openDrawer = async (button: Locator) => {
  await userEvent.click(button);

  await expect.element(drawer()).toBeVisible();
  // A press while the drawer slides in lands on a moving field and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

const pickCardinality = async (option: string) => {
  const choice = page.getByRole('option', { name: option, exact: true });
  await openPicker(
    drawer().getByTestId('cardinality-select').getByRole('button'),
    choice
  );
  await userEvent.click(choice);

  await expect
    .element(drawer().getByTestId('cardinality-select'))
    .toHaveTextContent(option);
};

const fillNewType = async (name: string, displayName: string) => {
  await openDrawer(page.getByTestId('add-relation-type-btn'));
  await userEvent.fill(input('name-input'), name);
  await userEvent.fill(input('display-name-input'), displayName);
  await userEvent.fill(
    input('rdf-predicate-input'),
    `https://example.org/${name}-new`
  );
};

closeToastsAfterEach();

describe('Glossary term relation settings', suiteTimeout(150_000), () => {
  test('a custom relation type is created from the drawer and listed', async () => {
    const sent = await open([BROADER]);

    await fillNewType('pwRelNew', 'PW Relation New');
    await pickCardinality('One to Many');
    await userEvent.click(drawer().getByTestId('save-btn'));

    await toast('Relation Type created successfully.');

    await expect
      .element(table().getByTestId('relation-name-pwRelNew'))
      .toBeVisible();
    await expect.element(drawer()).not.toBeInTheDocument();

    expect(sent.posts).toEqual([
      expect.objectContaining({
        name: 'pwRelNew',
        displayName: 'PW Relation New',
        rdfPredicate: 'https://example.org/pwRelNew-new',
        cardinality: { targetMax: 1 },
      }),
    ]);
  });

  test('editing a custom relation type keeps its name and sends the new display name', async () => {
    const sent = await open([BROADER, CUSTOM]);

    await openDrawer(page.getByTestId(`edit-${CUSTOM.name}-btn`));

    await expect.element(input('name-input')).toBeDisabled();
    await expect.element(input('name-input')).toHaveValue(CUSTOM.name);

    await userEvent.fill(input('display-name-input'), 'PW Updated');
    await userEvent.click(drawer().getByTestId('save-btn'));

    await toast('Relation Type updated successfully.');

    await expect.element(table().getByText('PW Updated')).toBeVisible();

    expect(sent.puts).toEqual([
      expect.objectContaining({ name: CUSTOM.name, displayName: 'PW Updated' }),
    ]);
  });

  test('a name the server already has is refused and the drawer stays open', async () => {
    const sent = await open([BROADER]);

    await fillNewType(BROADER.name, 'PW Duplicate Copy');
    await userEvent.click(drawer().getByTestId('save-btn'));

    await toast(/already exists/i);

    await expect.element(drawer()).toBeVisible();
    await expect.element(input('name-input')).toHaveValue(BROADER.name);

    expect(sent.posts).toHaveLength(1);
  });

  test('deleting a custom relation type hard-deletes it and removes its row', async () => {
    const sent = await open([BROADER, CUSTOM]);

    await userEvent.click(page.getByTestId(`delete-${CUSTOM.name}-btn`));
    await userEvent.click(page.getByTestId('confirm-delete-btn'));

    await toast('Relation Type deleted successfully!');

    await expect
      .element(table().getByTestId(`relation-name-${CUSTOM.name}`))
      .not.toBeInTheDocument();

    expect(sent.deletes).toEqual([`${CUSTOM.id}?hardDelete=true`]);
  });

  test('a system-defined relation type cannot be edited or deleted', async () => {
    await open([BROADER, CUSTOM]);

    await expect
      .element(page.getByTestId(`edit-${BROADER.name}-btn`))
      .toBeDisabled();
    await expect
      .element(page.getByTestId(`delete-${BROADER.name}-btn`))
      .toBeDisabled();
    await expect
      .element(page.getByTestId(`edit-${CUSTOM.name}-btn`))
      .toBeEnabled();
  });

  test('more relation types than a page are paged', async () => {
    const many = Array.from({ length: 16 }, (_, i) =>
      typeOf(`pwPage${String(i).padStart(2, '0')}`, i + 10)
    );
    await open(many);

    await expect.poll(() => rows().elements().length).toBe(15);
    await expect.element(page.getByLabelText('Current page')).toHaveValue('1');

    await userEvent.click(
      page.getByRole('button', { name: 'Next Page' }).first()
    );

    await expect.element(page.getByLabelText('Current page')).toHaveValue('2');
    await expect
      .element(table().getByTestId('relation-name-pwPage15'))
      .toBeVisible();
    await expect.poll(() => rows().elements().length).toBe(1);
  });
});
