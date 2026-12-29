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
 * A term page's manage menu: renaming the term, and changing its parent when
 * the socket never relays the move's completion. That the rename moves the
 * children and the move lands is GlossaryTermDeleteAndRenameIT's and
 * GlossaryTermHierarchyIT's.
 */
import { http, HttpResponse } from 'msw';
import { Socket } from 'socket.io-client';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Term_Actions_Glossary', 61);
const FQN = `${GLOSSARY.fullyQualifiedName}.PW_Moved`;
const PARENT_FQN = `${GLOSSARY.fullyQualifiedName}.PW_New_Parent`;

const termByFqn = async (fqn: string) =>
  (await (
    await fetch(`/api/v1/glossaryTerms/name/${fqn}`)
  ).json()) as GlossaryTerm;

const waitForHeader = async () => {
  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent('PW_Moved');

  await networkIdle();
};

const openManageMenu = async (item: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId(item));
};

describe('A term page’s manage menu', suiteTimeout(150_000), () => {
  test('renaming a term sends its new name and shows it in the header', async () => {
    serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: 'PW_Moved' }] }]);
    const server = serveEntity('glossaryTerms', await termByFqn(FQN));
    await renderApp(`/glossary/${FQN}`);
    await waitForHeader();

    await openManageMenu('rename-button');
    const dialog = page.getByRole('dialog');
    const name = dialog.getByCSS('#name');

    await expect.element(name).toHaveValue('PW_Moved');

    await userEvent.fill(name, 'PW_Renamed');
    await userEvent.click(dialog.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-name'))
      .toHaveTextContent('PW_Renamed');

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/name', value: 'PW_Renamed' }],
    ]);
  });

  test('Change Parent completes and opens the moved term when the socket never relays the move', async () => {
    serveGlossaryPage([
      {
        glossary: GLOSSARY,
        terms: [{ name: 'PW_Moved' }, { name: 'PW_New_Parent' }],
      },
    ]);
    const term = await termByFqn(FQN);
    const parent = await termByFqn(PARENT_FQN);
    const moved: GlossaryTerm = {
      ...term,
      fullyQualifiedName: `${PARENT_FQN}.${term.name}`,
      parent: { id: parent.id, type: 'glossaryTerm' },
    };
    const moves: unknown[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) =>
        new URL(request.url).searchParams.get('getHierarchy') === 'true'
          ? HttpResponse.json([
              { ...GLOSSARY, children: [{ ...parent, children: [] }] },
            ])
          : undefined
      ),
      http.put('/api/v1/glossaryTerms/:id/moveAsync', async ({ request }) => {
        moves.push(await request.json());

        return HttpResponse.json(
          { jobId: 'move-job-1', message: 'Move operation initiated' },
          { status: 202 }
        );
      }),
      // What the dialog polls once the move is sent: the term under its new parent.
      http.get('/api/v1/glossaryTerms/:id', ({ params }) =>
        params.id === term.id && moves.length
          ? HttpResponse.json(moved)
          : undefined
      ),
      http.get('/api/v1/glossaryTerms/name/:fqn', ({ params }) =>
        params.fqn === moved.fullyQualifiedName
          ? HttpResponse.json(moved)
          : undefined
      )
    );
    // Connected, but never relays the move's completion event.
    const silentSocket = { on: () => undefined, off: () => undefined };
    await renderApp(`/glossary/${FQN}`, undefined, {
      wrap: (app) => (
        <WebSocketContext.Provider
          value={{ socket: silentSocket as unknown as Socket }}>
          {app}
        </WebSocketContext.Provider>
      ),
    });
    await waitForHeader();

    await openManageMenu('change-parent-button');
    const modal = page.getByTestId('change-parent-hierarchy-modal');
    await userEvent.click(modal.getByTestId('change-parent-select'));
    await userEvent.fill(
      page.getByPlaceholder('Search Glossary Terms'),
      'PW_New_Parent'
    );
    await userEvent.click(page.getByTestId(`tree-node-${PARENT_FQN}`));
    await userEvent.click(modal.getByRole('button', { name: 'Save' }));

    await expect
      .element(modal, { timeout: scaled(15_000) })
      .not.toBeInTheDocument();
    await expect.poll(currentUrl).toBe(`/glossary/${moved.fullyQualifiedName}`);
    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW_Moved');

    expect(moves).toEqual([
      {
        parent: expect.objectContaining({
          id: parent.id,
          type: 'glossaryTerm',
        }),
      },
    ]);
  });
});
