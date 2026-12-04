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
 * Deleting from the glossary page: the delete dialog sends an async hard
 * delete, a deleted glossary leaves the left panel at once, and a delete job
 * the server reports as failed puts it back. That the job deletes is
 * GlossaryResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { Socket } from 'socket.io-client';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import NavBar from '../../../components/NavBar/NavBar';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { Glossary } from '../../../generated/entity/data/glossary';
import i18next from '../../../utils/i18next/LocalUtil';
import localUtilClassBase from '../../../utils/i18next/LocalUtilClassBase';
import { PushSocket } from '../fixtures/csvImport';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, TermNode } from './glossaryPage';

const A = glossaryOf('PW_Delete_A', 51);
const B = glossaryOf('PW_Delete_B', 52);
const C = glossaryOf('PW_Delete_C', 53);

interface DeleteServer {
  /** Each async DELETE, as `<path>?<query>`. */
  deletes: string[];
  socket: PushSocket;
  /** Sends the delete channel's frame for `jobId`, as the server does when the job ends. */
  finish: (
    jobId: string,
    entity: Glossary,
    status: 'COMPLETED' | 'FAILED'
  ) => void;
}

/**
 * The glossary page over `glossaries`. An async DELETE answers with a job id
 * and, unless `keep` names the glossary, removes it from the listing, as a
 * finished delete job does.
 */
const serve = (
  glossaries: { glossary: Glossary; terms: TermNode[] }[],
  keep: string[] = []
): DeleteServer => {
  serveGlossaryPage(glossaries);
  const listeners = new Map<string, (frame: string) => void>();
  const server: DeleteServer = {
    deletes: [],
    socket: {
      on: (channel, listener) => listeners.set(channel, listener),
      off: (channel) => listeners.delete(channel),
    },
    finish: (jobId, entity, status) =>
      listeners.get('deleteEntityChannel')?.(
        JSON.stringify({
          jobId,
          status,
          entityName: entity.name,
          error: status === 'FAILED' ? 'Delete failed' : null,
        })
      ),
  };
  const remove = async ({ request }: { request: Request }) => {
    const url = new URL(request.url);
    server.deletes.push(`${url.pathname}${url.search}`);
    const id = url.pathname.split('/').pop();
    const i = glossaries.findIndex((g) => g.glossary.id === id);
    if (i >= 0 && !keep.includes(glossaries[i].glossary.name)) {
      glossaries.splice(i, 1);
    }

    return HttpResponse.json({
      jobId: `delete-job-${server.deletes.length}`,
      message: 'Delete operation initiated',
    });
  };
  worker.use(
    http.delete('/api/v1/glossaries/async/:id', remove),
    http.delete('/api/v1/glossaryTerms/async/:id', remove)
  );

  return server;
};

const leftPanelLink = (name: string) =>
  page.getByTestId('glossary-left-panel').getByRole('link', { name });

const deleteActive = async (name: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('delete-button'));
  const modal = page.getByTestId('delete-modal');

  await expect
    .element(modal.getByTestId('modal-header'))
    .toHaveTextContent(name);

  await userEvent.click(modal.getByTestId('confirm-button'));

  await expect.element(modal).not.toBeInTheDocument();
};

const openGlossary = async (glossary: Glossary) => {
  await userEvent.click(leftPanelLink(glossary.displayName ?? ''));

  await expect
    .element(page.getByTestId('entity-header-name'))
    .toHaveTextContent(glossary.name);

  await networkIdle();
};

describe('Deleting glossaries', suiteTimeout(150_000), () => {
  test('a term, then its glossary, are deleted through the dialog as async hard deletes', async () => {
    const server = serve([
      { glossary: A, terms: [{ name: 'PW_Delete_Term' }] },
    ]);
    await renderApp(`/glossary/${A.fullyQualifiedName}.PW_Delete_Term`);

    await expect
      .element(page.getByTestId('entity-header-name'), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('PW_Delete_Term');

    await deleteActive('PW_Delete_Term');

    await expect.poll(currentUrl).toBe(`/glossary/${A.fullyQualifiedName}`);

    await deleteActive(A.name);

    await expect.poll(currentUrl).toBe('/glossary');

    expect(server.deletes).toEqual([
      expect.stringMatching(
        /^\/api\/v1\/glossaryTerms\/async\/[\w-]+\?hardDelete=true&recursive=true$/
      ),
      `/api/v1/glossaries/async/${A.id}?hardDelete=true&recursive=true`,
    ]);
  });

  test('deleted glossaries leave the left panel at once and the others stay', async () => {
    const server = serve([
      { glossary: A, terms: [] },
      { glossary: B, terms: [] },
      { glossary: C, terms: [] },
    ]);
    await renderApp(`/glossary/${A.fullyQualifiedName}`);

    await expect
      .element(leftPanelLink(C.displayName ?? ''), { timeout: scaled(60_000) })
      .toBeVisible();

    await networkIdle();

    await deleteActive(A.name);
    await openGlossary(B);
    await deleteActive(B.name);

    await expect
      .element(leftPanelLink(A.displayName ?? ''))
      .not.toBeInTheDocument();
    await expect
      .element(leftPanelLink(B.displayName ?? ''))
      .not.toBeInTheDocument();
    await expect.element(leftPanelLink(C.displayName ?? '')).toBeVisible();

    expect(server.deletes).toHaveLength(2);
  });

  test('a delete job that fails puts the glossary back; the others stay as they are', async () => {
    const server = serve(
      [
        { glossary: B, terms: [] },
        { glossary: C, terms: [] },
      ],
      [B.name]
    );
    // The navbar is what listens on the delete channel; it reads its version,
    // search mode, domains and the signed-in user.
    worker.use(
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
      http.get('/api/v1/system/version', () =>
        HttpResponse.json({ version: '1.0.0' })
      ),
      http.get('/api/v1/system/search/nlq', () =>
        HttpResponse.json({ enabled: false })
      ),
      http.get('/api/v1/domains/hierarchy', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await renderApp(`/glossary/${B.fullyQualifiedName}`, undefined, {
      router: (
        <>
          <NavBar />
          <AuthenticatedAppRouter />
        </>
      ),
      wrap: (app) => (
        <WebSocketContext.Provider
          value={{ socket: server.socket as unknown as Socket }}>
          {app}
        </WebSocketContext.Provider>
      ),
    });

    await expect
      .element(leftPanelLink(C.displayName ?? ''), { timeout: scaled(60_000) })
      .toBeVisible();

    await networkIdle();

    await deleteActive(B.name);

    await expect
      .element(leftPanelLink(B.displayName ?? ''))
      .not.toBeInTheDocument();

    server.finish('delete-job-1', B, 'FAILED');

    await expect.element(leftPanelLink(B.displayName ?? '')).toBeVisible();
    await expect.element(leftPanelLink(C.displayName ?? '')).toBeVisible();
  });

  test('in German the delete dialog still names the glossary and deletes it', async () => {
    const server = serve([{ glossary: A, terms: [] }]);
    // NavBar's language menu: load the locale, switch, reload the page.
    await localUtilClassBase.loadLocales('de-DE');
    await i18next.changeLanguage('de-DE');
    try {
      await renderApp(`/glossary/${A.fullyQualifiedName}`);

      await expect
        .element(page.getByTestId('entity-header-display-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(A.displayName ?? '');

      await networkIdle();

      await deleteActive(A.name);

      await expect
        .element(page.getByTestId('delete-modal'))
        .not.toBeInTheDocument();
      await expect
        .poll(() => server.deletes)
        .toEqual([
          `/api/v1/glossaries/async/${A.id}?hardDelete=true&recursive=true`,
        ]);
    } finally {
      await i18next.changeLanguage('en-US');
    }
  });
});
