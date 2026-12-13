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
 * Creating a glossary with its optional fields: the form sends the tags,
 * owners, reviewers and domain picked, the active navbar domain is filled in
 * for the user, and the new glossary's page shows them. That the server
 * stores them is GlossaryResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateGlossary } from '../../../generated/api/data/createGlossary';
import { Glossary } from '../../../generated/entity/data/glossary';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  fillDescription,
  fillName,
  glossaryOf,
  openDrawer,
  pickFormOption,
  serveGlossaryPage,
} from './glossaryPage';

const EXISTING = glossaryOf('PW_Existing_Glossary', 41);

const ref = (
  entity: {
    id?: string;
    name?: string;
    displayName?: string;
    fullyQualifiedName?: string;
  },
  type: string
) => ({
  id: entity.id ?? '',
  type,
  name: entity.name,
  displayName: entity.displayName,
  fullyQualifiedName: entity.fullyQualifiedName,
});

/**
 * The Glossary page with one glossary; a create is stored, so the page the
 * form navigates to finds the new glossary. Returns the bodies sent.
 */
const serve = () => {
  servePickers({ domain: DOMAINS });
  const glossaries = [{ glossary: EXISTING, terms: [] }];
  serveGlossaryPage(glossaries);
  const creates: CreateGlossary[] = [];
  worker.use(
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/glossaries', async ({ request }) => {
      const body = (await request.json()) as CreateGlossary;
      creates.push(body);
      const owner = (id: string) =>
        ref(USERS.find((u) => u.id === id) ?? { id }, 'user');
      const created: Glossary = {
        id: uid('7c2e3f9d', creates.length),
        name: body.name,
        displayName: body.displayName || body.name,
        fullyQualifiedName: body.name,
        description: body.description,
        tags: body.tags,
        owners: body.owners?.map((o) => owner(o.id)),
        reviewers: body.reviewers?.map((o) => owner(o.id)),
        domains: DOMAINS.filter((d) =>
          body.domains?.includes(d.fullyQualifiedName ?? '')
        ).map((d) => ref(d, 'domain')),
      };
      glossaries.push({ glossary: created, terms: [] });

      return HttpResponse.json(created, { status: 201 });
    })
  );

  return creates;
};

const openAddGlossary = async () => {
  await renderApp(`/glossary/${EXISTING.fullyQualifiedName}`);
  await openDrawer(page.getByTestId('add-glossary'), 'Add Glossary');

  return page.getByTestId('add-glossary-form');
};

const save = async () => {
  await userEvent.click(page.getByTestId('save-glossary'));

  await expect
    .element(page.getByTestId('add-glossary-form'))
    .not.toBeInTheDocument();

  await networkIdle();
};

describe('Creating a glossary', suiteTimeout(150_000), () => {
  test('tags, owners, reviewers and a domain picked in the form are sent and shown', async () => {
    const creates = serve();
    const form = await openAddGlossary();
    await fillName(form, 'PW_New_Glossary');
    await fillDescription(form, 'Glossary with every optional field');

    await userEvent.click(form.getByTestId('tags-container'));
    const menu = page.getByTestId('drop-down-menu');
    await userEvent.fill(
      menu.getByTestId('search-input'),
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? ''
    );

    // The tag search replaces the list after a debounce: wait for it to land.
    await expect
      .element(menu.getByTestId(PII_NONE.fullyQualifiedName ?? ''))
      .not.toBeInTheDocument();

    await userEvent.click(
      menu.getByTestId(PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '')
    );
    await userEvent.keyboard('{Escape}');

    await expect.element(menu).not.toBeInTheDocument();

    await pickFormOption(
      page.getByTestId('add-glossary-form'),
      'owners',
      USERS[0].displayName ?? '',
      USERS[1].displayName ?? ''
    );
    await pickFormOption(
      page.getByTestId('add-glossary-form'),
      'reviewers',
      USERS[2].displayName ?? '',
      USERS[1].displayName ?? ''
    );
    await pickFormOption(
      page.getByTestId('add-glossary-form'),
      'domains',
      DOMAINS[0].displayName ?? '',
      DOMAINS[1].displayName ?? ''
    );
    await save();

    expect(creates).toEqual([
      expect.objectContaining({
        name: 'PW_New_Glossary',
        tags: [
          expect.objectContaining({
            tagFQN: PERSONAL_DATA_PERSONAL.fullyQualifiedName,
          }),
        ],
        owners: [expect.objectContaining({ id: USERS[0].id, type: 'user' })],
        reviewers: [expect.objectContaining({ id: USERS[2].id, type: 'user' })],
        domains: [DOMAINS[0].fullyQualifiedName],
      }),
    ]);

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(30_000),
      })
      .toHaveTextContent('PW_New_Glossary');
    await expect
      .element(page.getByTestId('domain-link'))
      .toHaveTextContent(DOMAINS[0].displayName ?? '');
    await expect
      .element(
        page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId(USERS[0].displayName ?? '')
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('glossary-reviewer').getByTestId('owner-link'))
      .toHaveTextContent(USERS[2].displayName ?? '');
    await expect
      .element(
        page.getByTestId(`tag-${PERSONAL_DATA_PERSONAL.fullyQualifiedName}`)
      )
      .toBeVisible();
  });

  test('the active navbar domain is filled in and sent', async () => {
    const creates = serve();
    useDomainStore.setState({
      activeDomain: DOMAINS[0].fullyQualifiedName,
      activeDomainEntityRef: ref(DOMAINS[0], 'domain'),
    });
    const form = await openAddGlossary();

    await expect
      .element(form.getByTestId('domains'))
      .toHaveTextContent(DOMAINS[0].displayName ?? '');

    await fillName(form, 'PW_Domain_Glossary');
    await fillDescription(form, 'Glossary in the active domain');
    await save();

    expect(creates).toEqual([
      expect.objectContaining({
        name: 'PW_Domain_Glossary',
        domains: [DOMAINS[0].fullyQualifiedName],
      }),
    ]);

    await expect
      .element(page.getByTestId('domain-link'), { timeout: scaled(30_000) })
      .toHaveTextContent(DOMAINS[0].displayName ?? '');
  });
});
