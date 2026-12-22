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
 * The glossary and term page headers: renaming and changing a term's parent
 * from the manage menu, cancelling a delete, a page whose description was
 * removed, and a page the reader may not see. That the server applies the
 * rename or the move, or refuses the read, is GlossaryResourceIT's and the
 * GlossaryTerm*IT classes' job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, waitForTerms } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Header_Glossary', 11);

const openGlossary = async (glossary: Glossary = GLOSSARY) => {
  serveGlossaryPage([{ glossary, terms: [{ name: 'PW_Header_Term' }] }]);
  const server = serveEntity('glossaries', glossary);
  // The list holds the glossary as stored, so a rename shows up in it too.
  worker.use(
    http.get('/api/v1/glossaries', () =>
      HttpResponse.json({ data: [server.current()], paging: { total: 1 } })
    )
  );
  await renderApp(`/glossary/${glossary.fullyQualifiedName}`);
  await waitForTerms('PW_Header_Term');

  return server;
};

const TERM: GlossaryTerm = {
  id: uid('7c2e3f9d', 1),
  name: 'PW_Header_Term',
  displayName: 'PW_Header_Term',
  fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.PW_Header_Term`,
  description: 'Term PW_Header_Term',
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
};

const openTerm = async (term: GlossaryTerm = TERM) => {
  const requests = serveGlossaryPage([
    { glossary: GLOSSARY, terms: [{ name: 'PW_Header_Term' }] },
  ]);
  const fqn = term.fullyQualifiedName;
  const server = serveEntity('glossaryTerms', term);
  await renderApp(`/glossary/${fqn}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent('PW_Header_Term');

  await networkIdle();

  return { server, requests };
};

const openManageMenu = async (item: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId(item));
};

describe('Glossary page header', suiteTimeout(150_000), () => {
  test('renaming a glossary sends its new name and shows it in the header', async () => {
    const server = await openGlossary();

    await openManageMenu('rename-button');
    const dialog = page.getByRole('dialog');
    const name = dialog.getByCSS('#name');

    await expect.element(name).toHaveValue(GLOSSARY.name);

    await userEvent.fill(name, 'PW_Header_Glossary_renamed');
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent('PW_Header_Glossary_renamed');

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/name', value: 'PW_Header_Glossary_renamed' }],
    ]);
  });

  test('cancelling a glossary delete closes the dialog without deleting', async () => {
    const server = await openGlossary();

    await openManageMenu('delete-button');
    const modal = page.getByTestId('delete-modal');

    await expect
      .element(modal.getByTestId('modal-header'))
      .toHaveTextContent(GLOSSARY.name);

    await userEvent.click(modal.getByTestId('cancel-button'));

    await expect.element(modal).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent(GLOSSARY.name);

    await networkIdle();

    expect(server.deletes).toEqual([]);
  });

  test('cancelling a term delete closes the dialog without deleting', async () => {
    const { server } = await openTerm();

    await openManageMenu('delete-button');
    const modal = page.getByTestId('delete-modal');

    await expect
      .element(modal.getByTestId('modal-header'))
      .toHaveTextContent('PW_Header_Term');

    await userEvent.click(modal.getByTestId('cancel-button'));

    await expect.element(modal).not.toBeInTheDocument();

    await networkIdle();

    expect(server.deletes).toEqual([]);
  });

  test('a glossary without a description opens', async () => {
    const { description: _description, ...glossary } = GLOSSARY;
    await openGlossary(glossary as Glossary);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(GLOSSARY.name);
  });

  test('a term without a description opens', async () => {
    const { description: _description, ...term } = TERM;
    await openTerm(term as GlossaryTerm);

    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent('PW_Header_Term');
  });

  test.each([
    ['glossary', 'glossaries', GLOSSARY.fullyQualifiedName],
    ['term', 'glossaryTerms', `${GLOSSARY.fullyQualifiedName}.PW_Header_Term`],
  ])(
    'a %s the reader may not see shows the empty state, not the permission page',
    async (_, endpoint, fqn) => {
      // Listings leave out what a deny rule refuses
      // (ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read),
      // so the page has to read the glossary by name.
      serveGlossaryPage([
        { glossary: glossaryOf('PW_Visible_Glossary', 12), terms: [] },
      ]);
      worker.use(
        http.get(`/api/v1/${endpoint}/name/:fqn`, () =>
          HttpResponse.json(
            { code: 403, message: 'Principal is not authorized' },
            { status: 403 }
          )
        )
      );
      await renderApp(`/glossary/${fqn}`);

      await expect
        .element(page.getByText('No data available'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      expect(
        page.getByTestId('permission-error-placeholder').query()
      ).toBeNull();
      expect(currentUrl()).toBe(`/glossary/${fqn}`);
    }
  );

  test.each([
    ['another term', 'term'],
    ['another glossary', 'glossary'],
  ] as const)(
    'changing a term’s parent to %s sends it as the new parent',
    async (_, target) => {
      const OTHER = glossaryOf('PW_Other_Glossary', 13);
      serveGlossaryPage([
        {
          glossary: GLOSSARY,
          terms: [{ name: 'PW_Header_Term' }, { name: 'PW_New_Parent' }],
        },
        { glossary: OTHER, terms: [] },
      ]);
      const parentFqn = `${GLOSSARY.fullyQualifiedName}.PW_New_Parent`;
      const parent = (await (
        await fetch(`/api/v1/glossaryTerms/name/${parentFqn}`)
      ).json()) as GlossaryTerm;
      const fqn = `${GLOSSARY.fullyQualifiedName}.PW_Header_Term`;
      const term = (await (
        await fetch(`/api/v1/glossaryTerms/name/${fqn}`)
      ).json()) as GlossaryTerm;
      const moves: unknown[] = [];
      const checks: unknown[] = [];
      worker.use(
        http.post(
          '/api/v1/glossaryTerms/:id/moveCheck',
          async ({ request }) => {
            checks.push(await request.json());

            return HttpResponse.json({ problems: [], total: 0 });
          }
        ),
        // The dialog polls the term until it sits under the new parent. No
        // FQN, so the dialog closes in place instead of routing to a new page.
        http.get('/api/v1/glossaryTerms/:id', ({ params }) => {
          if (params.id !== term.id || moves.length === 0) {
            return undefined;
          }

          return HttpResponse.json({
            ...term,
            fullyQualifiedName: undefined,
            ...(target === 'term'
              ? { parent: { id: parent.id, type: 'glossaryTerm' } }
              : {
                  parent: undefined,
                  glossary: { id: OTHER.id, type: 'glossary' },
                }),
          });
        }),
        // The picker's term search: matching terms nested under their glossary.
        http.get('/api/v1/search/query', ({ request }) => {
          const params = new URL(request.url).searchParams;
          if (params.get('getHierarchy') !== 'true') {
            return undefined;
          }

          return HttpResponse.json([
            { ...GLOSSARY, children: [{ ...parent, children: [] }] },
          ]);
        }),
        http.put('/api/v1/glossaryTerms/:id/moveAsync', async ({ request }) => {
          moves.push(await request.json());

          return HttpResponse.json({
            jobId: 'move-job-1',
            message: 'Move operation initiated',
          });
        })
      );
      await renderApp(`/glossary/${fqn}`);

      await expect
        .element(page.getByTestId('entity-header-display-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent('PW_Header_Term');

      await networkIdle();

      await openManageMenu('change-parent-button');
      const modal = page.getByTestId('change-parent-hierarchy-modal');
      await userEvent.click(modal.getByTestId('change-parent-select'));
      const node =
        target === 'term'
          ? page.getByTestId(`tree-node-${parentFqn}`)
          : page.getByTestId(`tree-node-${OTHER.name}`);
      if (target === 'term') {
        await userEvent.fill(
          page.getByPlaceholder('Search Glossary Terms'),
          'PW_New_Parent'
        );
      }
      await userEvent.click(node);

      // The server allows the move, so Save is enabled once the check is back.
      await expect
        .element(modal.getByRole('button', { name: 'Save' }))
        .toBeEnabled();

      expect(checks).toEqual([
        {
          parent: expect.objectContaining(
            target === 'term'
              ? { id: parent.id, type: 'glossaryTerm' }
              : { id: OTHER.id, type: 'glossary' }
          ),
        },
      ]);

      await userEvent.click(modal.getByRole('button', { name: 'Save' }));

      await expect
        .element(modal, { timeout: scaled(15_000) })
        .not.toBeInTheDocument();

      expect(moves).toEqual([
        {
          parent: expect.objectContaining(
            target === 'term'
              ? { id: parent.id, type: 'glossaryTerm' }
              : { id: OTHER.id, type: 'glossary' }
          ),
        },
      ]);
    }
  );

  test('the change-parent dialog lists what stops the move and keeps Save disabled', async () => {
    serveGlossaryPage([
      {
        glossary: GLOSSARY,
        terms: [{ name: 'PW_Header_Term' }, { name: 'PW_New_Parent' }],
      },
    ]);
    const parentFqn = `${GLOSSARY.fullyQualifiedName}.PW_New_Parent`;
    const parent = (await (
      await fetch(`/api/v1/glossaryTerms/name/${parentFqn}`)
    ).json()) as GlossaryTerm;
    const moves: unknown[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) =>
        new URL(request.url).searchParams.get('getHierarchy') === 'true'
          ? HttpResponse.json([
              { ...GLOSSARY, children: [{ ...parent, children: [] }] },
            ])
          : undefined
      ),
      http.post('/api/v1/glossaryTerms/:id/moveCheck', () =>
        HttpResponse.json({
          problems: [
            {
              term: `${GLOSSARY.fullyQualifiedName}.PW_Header_Term`,
              property: 'owner_team',
              kind: 'valueNotCovered',
            },
            {
              term: `${GLOSSARY.fullyQualifiedName}.PW_Header_Term.Child`,
              property: 'steward',
              kind: 'requiredValueMissing',
            },
          ],
          total: 3,
        })
      ),
      http.put('/api/v1/glossaryTerms/:id/moveAsync', async ({ request }) => {
        moves.push(await request.json());

        return HttpResponse.json({ jobId: 'move-job-1' });
      })
    );
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}.PW_Header_Term`);

    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('PW_Header_Term');

    await networkIdle();

    await openManageMenu('change-parent-button');
    const modal = page.getByTestId('change-parent-hierarchy-modal');
    await userEvent.click(modal.getByTestId('change-parent-select'));
    await userEvent.fill(
      page.getByPlaceholder('Search Glossary Terms'),
      'PW_New_Parent'
    );
    await userEvent.click(page.getByTestId(`tree-node-${parentFqn}`));

    const problems = modal.getByTestId('glossary-term-move-problems');

    await expect
      .element(problems)
      .toHaveTextContent(
        `${GLOSSARY.fullyQualifiedName}.PW_Header_Term holds a value for owner_team that no property at the new parent or glossary accepts.`
      );
    await expect
      .element(problems)
      .toHaveTextContent(
        `${GLOSSARY.fullyQualifiedName}.PW_Header_Term.Child has no value for steward, which is required at the new parent or glossary. Add the value first.`
      );
    await expect.element(problems).toHaveTextContent('and 1 more');
    await expect
      .element(modal.getByRole('button', { name: 'Save' }))
      .toBeDisabled();

    await networkIdle();

    expect(moves).toEqual([]);
  });

  test('cancelling the change-parent dialog sends nothing', async () => {
    serveGlossaryPage([
      { glossary: GLOSSARY, terms: [{ name: 'PW_Header_Term' }] },
    ]);
    const moves: unknown[] = [];
    worker.use(
      http.put('/api/v1/glossaryTerms/:id/moveAsync', async ({ request }) => {
        moves.push(await request.json());

        return HttpResponse.json({ jobId: 'move-job-1' });
      })
    );
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}.PW_Header_Term`);

    await expect
      .element(page.getByTestId('entity-header-display-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('PW_Header_Term');

    await openManageMenu('change-parent-button');
    const modal = page.getByTestId('change-parent-hierarchy-modal');
    await userEvent.click(modal.getByRole('button', { name: 'Cancel' }));

    await expect.element(modal).not.toBeInTheDocument();

    await networkIdle();

    expect(moves).toEqual([]);
  });
});
