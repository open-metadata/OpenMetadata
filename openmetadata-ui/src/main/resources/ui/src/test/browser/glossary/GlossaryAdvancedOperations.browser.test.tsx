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
 * playwright/e2e/Features/Glossary/GlossaryAdvancedOperations.spec.ts: the
 * glossary and term forms (mutual exclusivity, style, cancel, name limits)
 * and the in-place edits that replace or remove owners, reviewers, domains,
 * synonyms, references, related terms and tags. Each asserts what the page
 * sent and what it shows; that the server applies the write is
 * GlossaryResourceIT's and the GlossaryTerm*IT classes' job.
 */
import { Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateGlossary } from '../../../generated/api/data/createGlossary';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import {
  openOwnerPicker,
  servePickers,
  toggleTag,
  USERS,
  usersPanel,
} from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  fillDescription,
  fillName,
  glossaryOf,
  openDrawer,
  sent,
  serveGlossaryPage,
  termLink,
  termsTable,
  waitForTerms,
} from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Adv_Glossary', 71);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Adv_Term`;
const RELATED_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Adv_Related`;
const SIZE_ERROR = 'Name size must be between 1 and 128';

const userRef = (i: number) => ({
  id: USERS[i].id,
  type: 'user',
  name: USERS[i].name,
  displayName: USERS[i].displayName,
  fullyQualifiedName: USERS[i].fullyQualifiedName,
});

const TERM: GlossaryTerm = {
  id: uid('7c2e3fa1', 1),
  name: 'PW_Adv_Term',
  displayName: 'PW_Adv_Term',
  fullyQualifiedName: TERM_FQN,
  description: 'Term PW_Adv_Term',
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
};

/** The glossary page with the term and a sibling, plus the drawers' extras. */
const serve = () => {
  servePickers({ domain: DOMAINS });
  worker.use(
    http.get(
      '/api/v1/governance/intakeForms/entityType/:type',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/:type/customProperties', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    )
  );

  return serveGlossaryPage([
    {
      glossary: GLOSSARY,
      terms: [{ name: 'PW_Adv_Term' }, { name: 'PW_Adv_Related' }],
    },
  ]);
};

/** The glossary page, its glossary stored as `glossary` so edits show. */
const openGlossary = async (glossary: Glossary = GLOSSARY) => {
  const requests = serve();
  const server = serveEntity('glossaries', glossary);
  worker.use(
    http.get('/api/v1/glossaries', () =>
      HttpResponse.json({ data: [server.current()], paging: { total: 1 } })
    )
  );
  await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
  await waitForTerms('PW_Adv_Term');

  return { server, requests };
};

/** The term's own page, the term stored as `term`. */
const openTerm = async (term: GlossaryTerm) => {
  serve();
  const server = serveEntity('glossaryTerms', term);
  await renderApp(`/glossary/${TERM_FQN}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return server;
};

const ops = (patches: Operation[][]) => patches.flat();

const termForm = () => page.getByTestId('add-glossary-term-form');

const openAddTerm = async () => {
  const { requests } = await openGlossary();
  await openDrawer(
    page.getByTestId('add-new-tag-button-header'),
    'Add Glossary Term'
  );

  return requests;
};

const saveTerm = async () => {
  await userEvent.click(page.getByTestId('save-glossary-term'));

  await expect.element(termForm()).not.toBeInTheDocument();

  await networkIdle();
};

/** Replaces the users picked behind `trigger` with `pick` (none: cleared). */
const replaceUsers = async (trigger: string, pick?: number) => {
  await openOwnerPicker('Users', trigger);
  await userEvent.click(usersPanel().getByTestId('clear-all-button'));
  if (pick !== undefined) {
    await userEvent.fill(
      page.getByTestId('owner-select-users-search-bar'),
      USERS[pick].displayName
    );
    await userEvent.click(
      page
        .getByTestId('owner-option')
        .filter({ hasText: USERS[pick].displayName })
    );
  }
  await userEvent.click(usersPanel().getByTestId('selectable-list-update-btn'));

  await expect.element(usersPanel()).not.toBeInTheDocument();
};

const pickDomain = async (trigger: string, i: number) => {
  const target = `tree-node-${DOMAINS[i].fullyQualifiedName}`;
  await userEvent.click(page.getByTestId(trigger));
  await userEvent.fill(
    page.getByTestId('domain-selectable-tree-search'),
    DOMAINS[i].name
  );

  // The search replaces the tree after a debounce; click only its hit.
  await expect
    .poll(
      () =>
        page
          .getByCSS('[data-testid^="tree-node-"]')
          .elements()
          .map((n) => n.getAttribute('data-testid')),
      { timeout: 10_000 }
    )
    .toEqual([target]);

  await userEvent.click(page.getByTestId(target));

  await expect
    .element(page.getByTestId('domain-selectable-tree-search'))
    .not.toBeInTheDocument();
};

describe(
  'Glossary advanced operations: the forms',
  suiteTimeout(200_000),
  () => {
    test.each([false, true])(
      'a glossary created with mutual exclusivity %s sends it',
      async (exclusive) => {
        serve();
        const creates: CreateGlossary[] = [];
        worker.use(
          http.post('/api/v1/glossaries', async ({ request }) => {
            creates.push((await request.json()) as CreateGlossary);

            return HttpResponse.json(
              { ...GLOSSARY, mutuallyExclusive: exclusive },
              { status: 201 }
            );
          })
        );
        await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
        await openDrawer(page.getByTestId('add-glossary'), 'Add Glossary');
        const form = page.getByTestId('add-glossary-form');
        await fillName(form, 'PW_Exclusive');
        await fillDescription(form, 'Mutually exclusive glossary');
        const alert = form.getByTestId('form-item-alert');

        await expect.element(alert).not.toBeInTheDocument();

        if (exclusive) {
          await userEvent.click(form.getByTestId('mutually-exclusive-button'));

          await expect.element(alert).toBeVisible();
        }
        await userEvent.click(page.getByTestId('save-glossary'));

        await expect.element(form).not.toBeInTheDocument();

        expect(creates).toEqual([
          expect.objectContaining({
            name: 'PW_Exclusive',
            mutuallyExclusive: exclusive,
          }),
        ]);
      }
    );

    test.each([
      [
        'glossary',
        'add-glossary',
        'Add Glossary',
        'add-glossary-form',
        'cancel-glossary',
      ],
      [
        'term',
        'add-new-tag-button-header',
        'Add Glossary Term',
        'add-glossary-term-form',
        'cancel-glossary-term',
      ],
    ])(
      'cancelling a %s form sends nothing',
      async (_, trigger, heading, formId, cancel) => {
        const { requests } = await openGlossary();
        const posts: string[] = [];
        worker.use(
          http.post('/api/v1/glossaries', ({ request }) => {
            posts.push(request.url);

            return HttpResponse.json({}, { status: 201 });
          })
        );
        await openDrawer(page.getByTestId(trigger), heading);
        const form = page.getByTestId(formId);
        await fillName(form, 'PW_Cancelled');
        await fillDescription(form, 'This should be cancelled');
        await userEvent.click(page.getByTestId(cancel));

        await expect.element(form).not.toBeInTheDocument();

        await networkIdle();

        expect(posts).toEqual([]);
        expect(sent(requests, 'create')).toEqual([]);
        expect(termsTable().getByTestId('PW_Cancelled').query()).toBeNull();
      }
    );

    test.each([
      [
        'glossary',
        'add-glossary',
        'Add Glossary',
        'add-glossary-form',
        'save-glossary',
      ],
      [
        'term',
        'add-new-tag-button-header',
        'Add Glossary Term',
        'add-glossary-term-form',
        'save-glossary-term',
      ],
    ])(
      'a %s name over 128 characters is refused in the form',
      async (_, trigger, heading, formId, save) => {
        const { requests } = await openGlossary();
        await openDrawer(page.getByTestId(trigger), heading);
        const form = page.getByTestId(formId);
        const name = 'A'.repeat(150);
        await fillName(form, name);
        await fillDescription(form, 'Test description');
        await userEvent.click(page.getByTestId(save));

        await expect.element(form.getByText(SIZE_ERROR)).toBeVisible();
        await expect
          .element(form.getByCSS('[id="root/name"]'))
          .toHaveValue(name);

        expect(sent(requests, 'create')).toEqual([]);
      }
    );

    test('a term’s colour, icon URL or picked icon is sent as its style', async () => {
      const requests = await openAddTerm();
      const form = termForm();
      await fillName(form, 'PW_Color_Term');
      await fillDescription(form, 'Term with custom color');
      await userEvent.click(
        form.getByRole('button', { name: 'Select color #1470EF' })
      );
      await saveTerm();

      await openDrawer(
        page.getByTestId('add-new-tag-button-header'),
        'Add Glossary Term'
      );
      await fillName(termForm(), 'PW_Url_Term');
      await fillDescription(termForm(), 'Term with custom icon');
      await userEvent.click(termForm().getByTestId('icon-picker-btn'));
      await userEvent.click(page.getByRole('tab', { name: 'URL' }));
      await userEvent.fill(
        page.getByRole('textbox', { name: 'Icon URL' }),
        'https://example.com/icon.png'
      );
      await userEvent.keyboard('{Escape}');
      await saveTerm();

      await openDrawer(
        page.getByTestId('add-new-tag-button-header'),
        'Add Glossary Term'
      );
      await fillName(termForm(), 'PW_Grid_Term');
      await fillDescription(termForm(), 'Term with a built-in icon');
      await userEvent.click(termForm().getByTestId('icon-picker-btn'));
      await userEvent.click(
        page.getByRole('button', { name: 'Folder', exact: true })
      );
      await saveTerm();

      expect(sent(requests, 'create').map((r) => r.body?.style)).toEqual([
        expect.objectContaining({ color: '#1470EF' }),
        expect.objectContaining({ iconURL: 'https://example.com/icon.png' }),
        expect.objectContaining({ iconURL: 'Folder' }),
      ]);

      await expect.element(termLink('PW_Grid_Term')).toBeVisible();
    });

    test('a term with a long name and a long description is sent whole', async () => {
      const requests = await openAddTerm();
      const name = `${'A'.repeat(100)}1234567890`;
      const description = 'This is a test. '.repeat(350).trim();
      await fillName(termForm(), name);
      await userEvent.fill(
        termForm().getByCSS('.om-block-editor[contenteditable="true"]'),
        description
      );
      await saveTerm();

      const [create] = sent(requests, 'create');

      expect(create.body?.name).toBe(name);
      expect(create.body?.description?.length).toBeGreaterThan(5000);
    });

    test('a term’s colour and icon URL are changed from its row’s edit form', async () => {
      const { requests } = await openGlossary();
      const row = termsTable().getByCSS(`[data-row-key="${TERM_FQN}"]`);
      await userEvent.hover(row);
      await userEvent.click(row.getByTestId('edit-button'));

      await expect
        .element(page.getByTestId('form-heading'))
        .toHaveTextContent('Edit Glossary Term');

      await userEvent.click(
        termForm().getByRole('button', { name: 'Select color #05A580' })
      );
      await userEvent.click(termForm().getByTestId('icon-picker-btn'));
      await userEvent.click(page.getByRole('tab', { name: 'URL' }));
      await userEvent.fill(
        page.getByRole('textbox', { name: 'Icon URL' }),
        'https://example.com/new-icon.png'
      );
      await userEvent.keyboard('{Escape}');
      await saveTerm();

      const patch = sent(requests, 'patch').flatMap((r) => r.ops ?? []);

      expect(patch).toContainEqual(
        expect.objectContaining({
          path: '/style',
          value: expect.objectContaining({
            color: '#05A580',
            iconURL: 'https://example.com/new-icon.png',
          }),
        })
      );
    });
  }
);

describe(
  'Glossary advanced operations: in-place edits',
  suiteTimeout(200_000),
  () => {
    test('a second owner is added to a glossary next to the first', async () => {
      const { server } = await openGlossary({
        ...GLOSSARY,
        owners: [userRef(0)],
      });
      await openOwnerPicker('Users', 'edit-owner');
      await userEvent.fill(
        page.getByTestId('owner-select-users-search-bar'),
        USERS[1].displayName
      );
      await userEvent.click(
        page
          .getByTestId('owner-option')
          .filter({ hasText: USERS[1].displayName })
      );
      await userEvent.click(
        usersPanel().getByTestId('selectable-list-update-btn')
      );
      const owners = page.getByTestId('glossary-right-panel-owner-link');

      await expect
        .element(owners.getByTestId(USERS[1].displayName))
        .toBeVisible();
      await expect
        .element(owners.getByTestId(USERS[0].displayName))
        .toBeVisible();

      expect(server.current().owners?.map((o) => o.id)).toEqual([
        USERS[0].id,
        USERS[1].id,
      ]);
    });

    test('a glossary’s owner and reviewer are each replaced', async () => {
      const { server } = await openGlossary({
        ...GLOSSARY,
        owners: [userRef(0)],
        reviewers: [userRef(0)],
      });
      const owners = page.getByTestId('glossary-right-panel-owner-link');
      await replaceUsers('edit-owner', 1);

      await expect
        .element(owners.getByTestId(USERS[1].displayName))
        .toBeVisible();
      await expect
        .element(owners.getByTestId(USERS[0].displayName))
        .not.toBeInTheDocument();

      await replaceUsers('edit-reviewer-button', 2);

      await expect
        .element(page.getByTestId('glossary-reviewer-name'))
        .toHaveTextContent(USERS[2].displayName);

      expect(server.current()).toEqual(
        expect.objectContaining({
          owners: [expect.objectContaining({ id: USERS[1].id })],
          reviewers: [expect.objectContaining({ id: USERS[2].id })],
        })
      );
    });

    test('a glossary’s domain is set, changed, then removed', async () => {
      const { server } = await openGlossary();
      await pickDomain('add-domain', 0);

      await expect
        .element(page.getByTestId('domain-link'))
        .toHaveTextContent(DOMAINS[0].displayName ?? '');

      await pickDomain('edit-domain', 1);

      await expect
        .element(page.getByTestId('domain-link'))
        .toHaveTextContent(DOMAINS[1].displayName ?? '');

      await pickDomain('edit-domain', 1);

      await expect
        .element(page.getByTestId('domain-link'))
        .not.toBeInTheDocument();

      expect(server.patches).toHaveLength(3);
      await expect.poll(() => server.current().domains ?? []).toEqual([]);
    });

    test('a term’s synonyms are all cleared', async () => {
      const server = await openTerm({
        ...TERM,
        synonyms: ['Synonym1', 'Synonym2', 'Synonym3'],
      });
      await userEvent.click(
        page.getByTestId('synonyms-container').getByTestId('edit-button')
      );
      for (const synonym of ['Synonym1', 'Synonym2', 'Synonym3']) {
        await userEvent.click(page.getByTestId(`remove-synonym-${synonym}`));
      }
      await userEvent.click(page.getByTestId('save-synonym-btn'));

      await expect.poll(() => server.current().synonyms ?? []).toEqual([]);
      await expect
        .element(page.getByTestId('Synonym1'))
        .not.toBeInTheDocument();
    });

    test('a reference’s name and URL are edited, then one of two is removed', async () => {
      const server = await openTerm({
        ...TERM,
        references: [
          { name: 'KeepRef', endpoint: 'http://keep.com' },
          { name: 'OriginalRef', endpoint: 'http://old-url.com' },
        ],
      });
      const edit = () =>
        userEvent.click(
          page.getByTestId('references-container').getByTestId('edit-button')
        );
      const modal = page.getByTestId('glossary-term-references-modal');
      await edit();
      await userEvent.fill(
        modal.getByCSS('#references_1_name'),
        'UpdatedRefName'
      );
      await userEvent.fill(
        modal.getByCSS('#references_1_endpoint'),
        'http://new-url.com'
      );
      await userEvent.click(modal.getByTestId('save-btn'));

      await expect
        .element(page.getByTestId('reference-link-UpdatedRefName'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('reference-link-OriginalRef'))
        .not.toBeInTheDocument();

      await edit();
      await userEvent.click(modal.getByTestId('delete-ref-btn').nth(1));
      await userEvent.click(modal.getByTestId('save-btn'));

      await expect
        .element(page.getByTestId('reference-link-UpdatedRefName'))
        .not.toBeInTheDocument();

      expect(server.current().references).toEqual([
        { name: 'KeepRef', endpoint: 'http://keep.com' },
      ]);
    });

    test('a related term is removed', async () => {
      const server = await openTerm({
        ...TERM,
        relatedTerms: [
          {
            relationType: 'relatedTo',
            term: {
              id: uid('7c2e3fa1', 2),
              type: 'glossaryTerm',
              name: 'PW_Adv_Related',
              displayName: 'PW_Adv_Related',
              fullyQualifiedName: RELATED_FQN,
            },
          },
        ],
      });
      const related = page.getByTestId('related-term-container');

      await expect.element(related.getByTestId('PW_Adv_Related')).toBeVisible();

      await userEvent.click(related.getByTestId('edit-button'));
      await userEvent.click(
        page.getByCSS('[data-testid^="remove-row-"]').first()
      );
      await userEvent.click(page.getByTestId('save-related-terms'));

      await expect
        .element(related.getByTestId('PW_Adv_Related'))
        .not.toBeInTheDocument();

      await expect.poll(() => server.current().relatedTerms ?? []).toEqual([]);
    });

    test('a term’s owner and reviewer are each removed', async () => {
      const server = await openTerm({
        ...TERM,
        owners: [userRef(0)],
        reviewers: [userRef(1)],
      });
      const owners = page.getByTestId('glossary-right-panel-owner-link');

      await expect
        .element(owners.getByTestId(USERS[0].displayName))
        .toBeVisible();

      await replaceUsers('edit-owner');

      await expect
        .element(owners.getByTestId(USERS[0].displayName))
        .not.toBeInTheDocument();

      await replaceUsers('edit-reviewer-button');

      await expect
        .element(
          page.getByTestId('glossary-reviewer').getByText(USERS[1].displayName)
        )
        .not.toBeInTheDocument();

      await expect.poll(() => server.current().owners ?? []).toEqual([]);
      await expect.poll(() => server.current().reviewers ?? []).toEqual([]);
    });

    test('a term’s tag is removed after confirming', async () => {
      const fqn = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
      const server = await openTerm({
        ...TERM,
        tags: [
          {
            tagFQN: fqn,
            source: TagSource.Classification,
            labelType: LabelType.Manual,
            state: State.Confirmed,
          },
        ],
      });
      worker.use(
        http.put('/api/v1/glossaryTerms/:id/tags/validate', () =>
          HttpResponse.json({
            status: 'success',
            numberOfRowsProcessed: 0,
            numberOfRowsPassed: 0,
            numberOfRowsFailed: 0,
          })
        )
      );

      await expect.element(page.getByTestId(`tag-${fqn}`)).toBeVisible();

      await toggleTag(page.getByTestId('glossary-term'), fqn, false);
      await userEvent.click(page.getByRole('button', { name: 'Yes, confirm' }));

      await expect
        .element(page.getByTestId(`tag-${fqn}`))
        .not.toBeInTheDocument();

      await expect.poll(() => server.current().tags ?? []).toEqual([]);
    });

    test('a term’s display name is changed from the manage menu', async () => {
      const server = await openTerm(TERM);
      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(page.getByTestId('rename-button'));
      const modal = page.getByTestId('entity-name-modal');
      await userEvent.fill(modal.getByCSS('#displayName'), 'PW Renamed Term');
      await userEvent.click(modal.getByTestId('save-button'));

      await expect
        .element(page.getByTestId('entity-header-display-name'))
        .toHaveTextContent('PW Renamed Term');

      expect(ops(server.patches)).toContainEqual(
        expect.objectContaining({
          path: '/displayName',
          value: 'PW Renamed Term',
        })
      );
    });
  }
);
