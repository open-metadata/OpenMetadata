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
 * A classification's tags table: each tag's enable/disable switch, which a
 * role without EditAll, or a disabled classification, cannot use; and the Add
 * Tag form, whose domain lands in the create request. That the server keeps
 * the domain and the disabled flag is TagResourceIT's job.
 */
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateTag } from '../../../generated/api/classification/createTag';
import { Classification } from '../../../generated/entity/classification/classification';
import { Tag } from '../../../generated/entity/classification/tag';
import { Persona } from '../../../generated/entity/teams/persona';
import { servePickers } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { ADMIN, DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { classificationOf, tagOf } from './tagPage';

const CLASSIFICATION = classificationOf('PwToggles', 3);
const TAG = tagOf(CLASSIFICATION, 'PwToggleTag', 3);

/** The classification page with one tag; PATCHes and creates are recorded. */
const serveClassification = (
  persona: Persona,
  classification: Classification = CLASSIFICATION
) => {
  let tags: Tag[] = [TAG];
  const patches: Operation[][] = [];
  const creates: CreateTag[] = [];
  servePickers({ domain: DOMAINS });
  servePersona(persona);
  worker.use(
    http.get('/api/v1/classifications', () =>
      HttpResponse.json({ data: [classification], paging: { total: 1 } })
    ),
    http.get('/api/v1/classifications/name/:fqn', () =>
      HttpResponse.json(classification)
    ),
    http.get('/api/v1/tags', () =>
      HttpResponse.json({ data: tags, paging: { total: tags.length } })
    ),
    http.patch('/api/v1/tags/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      patches.push(ops);
      tags = tags.map((t) =>
        t.id === params.id ? applyPatch(deepClone(t), ops).newDocument : t
      );

      return HttpResponse.json(tags.find((t) => t.id === params.id));
    }),
    http.post('/api/v1/tags', async ({ request }) => {
      const body = (await request.json()) as CreateTag;
      creates.push(body);
      const created = tagOf(classification, body.name, 4, {
        displayName: body.displayName,
        description: body.description,
      });
      tags = [...tags, created];

      return HttpResponse.json(created, { status: 201 });
    })
  );

  return { patches, creates };
};

const openClassification = async (persona: Persona) => {
  await renderApp(`/tags/${CLASSIFICATION.name}`, persona.user);
  const toggle = page
    .getByTestId(`tag-disable-toggle-${TAG.name}`)
    .getByRole('switch');

  await expect.element(toggle, { timeout: scaled(60_000) }).toBeVisible();

  return toggle;
};

describe('Classification tags', suiteTimeout(150_000), () => {
  test('a tag is disabled and enabled again from its switch', async () => {
    const { patches } = serveClassification(ADMIN);
    const toggle = await openClassification(ADMIN);

    await expect.element(toggle).toBeChecked();

    await userEvent.click(page.getByTestId(`tag-disable-toggle-${TAG.name}`));

    await expect.element(toggle).not.toBeChecked();
    await expect.poll(() => patches).toHaveLength(1);

    await userEvent.click(page.getByTestId(`tag-disable-toggle-${TAG.name}`));

    await expect.element(toggle).toBeChecked();
    await expect
      .poll(() => patches)
      .toEqual([
        [{ op: 'replace', path: '/disabled', value: true }],
        [{ op: 'replace', path: '/disabled', value: false }],
      ]);
  });

  test('a disabled classification disables its tags’ switches', async () => {
    serveClassification(ADMIN, { ...CLASSIFICATION, disabled: true });
    const toggle = await openClassification(ADMIN);

    await expect.element(toggle).toBeDisabled();
  });

  test('a role without EditAll sees the switch but cannot use it', async () => {
    serveClassification(DATA_CONSUMER);
    const toggle = await openClassification(DATA_CONSUMER);

    await expect.element(toggle).toBeDisabled();
  });

  test('a new tag is validated, then created with its domain', async () => {
    const { creates } = serveClassification(ADMIN);
    await openClassification(ADMIN);
    const domain = DOMAINS[0];

    await userEvent.click(page.getByTestId('add-new-tag-button'));
    const form = page.getByTestId('tags-form');

    await expect.element(form).toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.element(page.getByText('Name is required')).toBeVisible();
    await expect
      .element(page.getByText('Description is required'))
      .toBeVisible();

    await userEvent.fill(
      form.getByTestId('name').getByRole('textbox'),
      'PwNewTag'
    );
    await userEvent.fill(
      form.getByTestId('displayName').getByRole('textbox'),
      'PW New Tag'
    );
    await userEvent.fill(
      form.getByCSS('.om-block-editor[contenteditable="true"]'),
      'This is the PlaywrightTag'
    );
    const domainInput = form.getByTestId('domain-select').getByRole('combobox');
    await userEvent.click(domainInput);
    await userEvent.fill(domainInput, domain.displayName ?? domain.name);
    await userEvent.click(
      page.getByRole('option', { name: domain.displayName ?? domain.name })
    );
    // The autocomplete keeps its listbox open on a pick; close it first.
    await userEvent.click(page.getByTestId('drawer-heading'));

    await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.poll(() => creates).toHaveLength(1);

    expect(creates[0]).toEqual(
      expect.objectContaining({
        name: 'PwNewTag',
        displayName: 'PW New Tag',
        classification: CLASSIFICATION.fullyQualifiedName,
        domains: [domain.fullyQualifiedName],
      })
    );
  });
});
