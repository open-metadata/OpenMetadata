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
 * The Add Glossary and Add Glossary Term drawers refuse a missing name or
 * description without sending anything, and show the server's duplicate-name
 * conflict on the name field. That the server refuses a duplicate is
 * GlossaryResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Form_Glossary', 3);

/** Records what each form sends; the server answers a create with `status`. */
const serveCreates = (status: number) => {
  const creates: { path: string; body: unknown }[] = [];
  const create = async ({ request }: { request: Request }) => {
    creates.push({
      path: new URL(request.url).pathname,
      body: await request.json(),
    });

    return HttpResponse.json(
      { code: status, message: 'Entity already exists' },
      { status }
    );
  };
  worker.use(
    // No intake form or custom properties configured.
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/glossaries', create),
    http.post('/api/v1/glossaryTerms', create)
  );

  return creates;
};

/** Opens a drawer from `button` once it has finished sliding in. */
const openDrawer = async (button: Locator, heading: string) => {
  await expect.element(button, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(button);

  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent(heading);
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

const openAddGlossary = async () => {
  const creates = serveCreates(400);
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [] }]);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await openDrawer(page.getByTestId('add-glossary'), 'Add Glossary');

  return { creates, form: page.getByTestId('add-glossary-form') };
};

const openAddTerm = async () => {
  const creates = serveCreates(400);
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [] }]);
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await openDrawer(
    page.getByTestId('add-new-tag-button-header'),
    'Add Glossary Term'
  );

  return { creates, form: page.getByTestId('add-glossary-term-form') };
};

const fillName = (form: Locator, name: string) =>
  userEvent.fill(form.getByCSS('[id="root/name"]'), name);

const fillDescription = async (form: Locator, text: string) => {
  const editor = form.getByCSS('.om-block-editor[contenteditable="true"]');
  await userEvent.click(editor);
  await userEvent.keyboard(text);

  await expect.poll(() => editor.element().textContent).toBe(text);
};

const save = (testId: string) => userEvent.click(page.getByTestId(testId));

describe('The glossary forms', suiteTimeout(150_000), () => {
  const forms = [
    ['Add Glossary', openAddGlossary, 'save-glossary'],
    ['Add Glossary Term', openAddTerm, 'save-glossary-term'],
  ] as const;

  test.each(forms)(
    '%s refuses a missing name without sending it',
    async (_, open, saveId) => {
      const { creates, form } = await open();
      await fillDescription(form, 'Test description');
      await save(saveId);

      await expect.element(form.getByText('Name is required')).toBeVisible();

      await networkIdle();

      expect(creates).toEqual([]);
    }
  );

  test.each(forms)(
    '%s refuses a missing description without sending it',
    async (_, open, saveId) => {
      const { creates, form } = await open();
      await fillName(form, 'PW_Unsent');
      await save(saveId);

      await expect
        .element(form.getByTestId('description'))
        .toHaveTextContent('Description is required');

      await networkIdle();

      expect(creates).toEqual([]);
    }
  );

  test('a glossary name the server already has is shown on the name field', async () => {
    const creates = serveCreates(409);
    serveGlossaryPage([{ glossary: GLOSSARY, terms: [] }]);
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await openDrawer(page.getByTestId('add-glossary'), 'Add Glossary');
    const form = page.getByTestId('add-glossary-form');

    await fillName(form, GLOSSARY.name);
    await fillDescription(form, 'Test description');
    await save('save-glossary');

    await expect
      .element(
        form.getByText(
          `Glossary "${GLOSSARY.name}" already exists. Duplicated glossaries are not allowed.`
        )
      )
      .toBeVisible();
    // The drawer stays open on the error.
    await expect.element(form).toBeVisible();

    expect(creates).toEqual([
      {
        path: '/api/v1/glossaries',
        body: expect.objectContaining({
          name: GLOSSARY.name,
          description: '<p>Test description</p>',
        }),
      },
    ]);
  });
});
