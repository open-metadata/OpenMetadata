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
 * The memory lifecycle as the Memories page shows it: which stages it lists,
 * the retired details, the URL that opens a memory and the admin's decision on
 * an Unprocessed one. What the server does with each request is covered by
 * ContextMemoryLifecycleIT.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ContextMemory,
  ContextMemoryStatus,
} from '../../../generated/entity/context/contextMemory';
import { queryClient } from '../../../queryClient';
import {
  AUTHOR,
  MEMORIES_API,
  memoryId,
  memoryOf,
  serveMemories,
  userRef,
} from '../../../test/browser/fixtures/contextMemories';
import { serveEntity } from '../../../test/browser/fixtures/entityPage';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const SUPERSEDED_REASON = 'Replaced by the corrected guidance';
const INVALIDATED_REASON = 'The source fact was disproven';
const MEMORIES_PAGE = '/context-center/memories';

const UNPROCESSED = memoryOf('lifecycle_unprocessed', AUTHOR, memoryId(1), {
  entityStatus: ContextMemoryStatus.Unprocessed,
});
const SUCCESSOR = memoryOf('lifecycle_successor', AUTHOR, memoryId(2));
const SUPERSEDED = memoryOf(
  'lifecycle_superseded',
  userRef(ADMIN),
  memoryId(3),
  {
    entityStatus: ContextMemoryStatus.Superseded,
    statusReason: SUPERSEDED_REASON,
    supersededBy: {
      id: SUCCESSOR.id,
      type: 'contextMemory',
      name: SUCCESSOR.name,
      fullyQualifiedName: SUCCESSOR.fullyQualifiedName,
    },
  }
);
const INVALIDATED = memoryOf('lifecycle_invalidated', AUTHOR, memoryId(4), {
  entityStatus: ContextMemoryStatus.Invalidated,
  statusReason: INVALIDATED_REASON,
});

/** GET of each memory by name or id, as a memory's detail view reads it. */
const serveMemoryDetails = (memories: ContextMemory[]) =>
  worker.use(
    http.get(`${MEMORIES_API}/name/:fqn`, ({ params }) => {
      const memory = memories.find(
        ({ fullyQualifiedName }) => fullyQualifiedName === params.fqn
      );

      return memory
        ? HttpResponse.json(memory)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get(`${MEMORIES_API}/:id`, ({ params }) => {
      const memory = memories.find(({ id }) => id === params.id);

      return memory
        ? HttpResponse.json(memory)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    })
  );

const row = (memory: ContextMemory) =>
  page.getByTestId(`memory-row-${memory.id}`);
const dialog = () => page.getByRole('dialog');
const statusFilter = () => page.getByTestId('memory-status-filter');

const openMemoriesPage = async (search = '') => {
  await renderApp(`${MEMORIES_PAGE}${search}`, ADMIN.user);

  await expect
    .element(page.getByTestId('context-center-memories-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const toggleStatus = async (label: string) => {
  await userEvent.click(statusFilter());
  await userEvent.click(page.getByRole('menuitemcheckbox', { name: label }));
  await userEvent.keyboard('{Escape}');
};

const search = (text: string) =>
  userEvent.fill(page.getByTestId('search-input').getByRole('textbox'), text);

/** A link the user follows from another page, or Back/Forward: the router hears a popstate. */
const visit = (url: string) => {
  globalThis.history.pushState(null, '', url);
  globalThis.dispatchEvent(new PopStateEvent('popstate'));
};

describe(
  'Context Center memories: lifecycle statuses',
  suiteTimeout(90_000),
  () => {
    beforeEach(() => {
      queryClient.clear();
    });

    test('the status filter combines with text search, author and sort', async () => {
      const { lists } = serveMemories(ADMIN, {
        memories: [SUCCESSOR, SUPERSEDED],
      });
      const lastList = () =>
        Object.fromEntries(lists.at(-1)?.searchParams ?? []);

      await openMemoriesPage();

      await expect.element(statusFilter()).toHaveTextContent('3 Statuses');
      await expect.element(row(SUCCESSOR)).toBeVisible();

      await search(SUPERSEDED.title ?? '');

      await expect.poll(lastList).toMatchObject({
        q: SUPERSEDED.title,
        statuses: 'Approved,Unprocessed,Draft',
      });
      await expect.element(row(SUCCESSOR)).not.toBeInTheDocument();
      await expect.element(row(SUPERSEDED)).not.toBeInTheDocument();

      await toggleStatus('Superseded');

      await expect.element(statusFilter()).toHaveTextContent('4 Statuses');
      await expect.element(row(SUPERSEDED)).toBeVisible();
      expect(lastList()).toMatchObject({
        q: SUPERSEDED.title,
        statuses: 'Approved,Unprocessed,Draft,Superseded',
      });

      await userEvent.click(
        page.getByTestId('memory-count-card-created-by-me')
      );

      await expect.poll(lastList).toMatchObject({
        q: SUPERSEDED.title,
        statuses: 'Approved,Unprocessed,Draft,Superseded',
        author: ADMIN.user.id,
      });
      await expect.element(row(SUPERSEDED)).toBeVisible();

      await userEvent.click(page.getByRole('button', { name: /^sort/i }));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Most used' })
      );

      await expect.poll(lastList).toMatchObject({
        q: SUPERSEDED.title,
        statuses: 'Approved,Unprocessed,Draft,Superseded',
        author: ADMIN.user.id,
        sortBy: 'appliedCount',
        sortOrder: 'desc',
      });
      await expect.element(row(SUPERSEDED)).toBeVisible();
    });

    test('unprocessed memories are listed by default and leave with their status', async () => {
      const { lists } = serveMemories(ADMIN, {
        memories: [UNPROCESSED, SUCCESSOR],
      });
      serveMemoryDetails([UNPROCESSED]);

      await openMemoriesPage();

      await expect
        .element(
          row(UNPROCESSED).getByTestId(`memory-status-${UNPROCESSED.id}`)
        )
        .toHaveTextContent('Unprocessed');
      expect(lists[0].searchParams.get('statuses')).toBe(
        'Approved,Unprocessed,Draft'
      );

      await userEvent.click(row(UNPROCESSED));

      await expect
        .element(dialog().getByTestId('memory-lifecycle-status'))
        .toHaveTextContent('Unprocessed');

      await userEvent.click(
        dialog().getByRole('button', { name: 'Cancel', exact: true })
      );

      await expect.element(dialog()).not.toBeInTheDocument();

      await toggleStatus('Unprocessed');

      await expect.element(statusFilter()).toHaveTextContent('2 Statuses');
      await expect.element(row(UNPROCESSED)).not.toBeInTheDocument();
      await expect.element(row(SUCCESSOR)).toBeVisible();
      expect(lists.at(-1)?.searchParams.get('statuses')).toBe('Approved,Draft');
    });

    test('a superseded memory shows its reason and opens its successor', async () => {
      serveMemories(ADMIN, { memories: [SUCCESSOR, SUPERSEDED] });
      serveMemoryDetails([SUCCESSOR, SUPERSEDED]);

      await openMemoriesPage();
      await toggleStatus('Superseded');

      await expect
        .element(row(SUPERSEDED).getByTestId(`memory-status-${SUPERSEDED.id}`))
        .toHaveTextContent('Superseded');
      await expect
        .element(
          row(SUPERSEDED).getByTestId(`memory-status-reason-${SUPERSEDED.id}`)
        )
        .toHaveTextContent(SUPERSEDED_REASON);

      await userEvent.click(row(SUPERSEDED));

      await expect
        .element(dialog().getByTestId('memory-lifecycle-status'))
        .toHaveTextContent('Superseded');
      await expect
        .element(dialog().getByTestId('memory-lifecycle-reason'))
        .toHaveTextContent(SUPERSEDED_REASON);

      await userEvent.click(dialog().getByTestId('memory-lifecycle-successor'));

      await expect.poll(currentUrl).toContain(`memory=${SUCCESSOR.name}`);
      await expect
        .element(dialog().getByText(SUCCESSOR.title ?? '', { exact: true }))
        .toBeVisible();
    });

    test('an invalidated memory shows why it was retired', async () => {
      serveMemories(ADMIN, { memories: [SUCCESSOR] });
      serveMemoryDetails([INVALIDATED]);

      await openMemoriesPage(`?memory=${INVALIDATED.name}`);

      await expect
        .element(dialog().getByTestId('memory-lifecycle-status'))
        .toHaveTextContent('Invalidated');
      await expect
        .element(dialog().getByTestId('memory-lifecycle-reason'))
        .toHaveTextContent(INVALIDATED_REASON);
    });

    test('a linked memory stays closed after cancel, escape, editing and successor navigation', async () => {
      serveMemories(ADMIN, { memories: [SUCCESSOR] });
      serveMemoryDetails([SUCCESSOR, SUPERSEDED]);
      const preserved = 'source=modal-regression';
      const successorUrl = `${MEMORIES_PAGE}?memory=${SUCCESSOR.name}&${preserved}`;

      await openMemoriesPage(`?memory=${SUPERSEDED.name}`);

      await expect
        .element(dialog().getByTestId('memory-lifecycle-status'), {
          timeout: scaled(30_000),
        })
        .toHaveTextContent('Superseded');

      await userEvent.click(dialog().getByTestId('memory-lifecycle-successor'));

      await expect
        .element(dialog().getByText(SUCCESSOR.title ?? '', { exact: true }))
        .toBeVisible();

      await userEvent.click(
        dialog().getByRole('button', { name: 'Cancel', exact: true })
      );

      await expect.element(dialog()).not.toBeInTheDocument();
      // The dialog unmounts a moment before the page drops ?memory= from the URL.
      await expect.poll(currentUrl).toBe(MEMORIES_PAGE);

      visit(successorUrl);

      await expect.element(dialog()).toBeVisible();

      await userEvent.keyboard('{Escape}');

      await expect.element(dialog()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toBe(`${MEMORIES_PAGE}?${preserved}`);

      visit(successorUrl);
      await userEvent.click(
        dialog().getByRole('button', { name: 'Edit', exact: true })
      );

      await expect
        .element(dialog().getByRole('textbox', { name: 'Title', exact: true }))
        .toBeEnabled();

      await userEvent.click(
        dialog().getByRole('button', { name: 'Cancel', exact: true })
      );

      await expect.element(dialog()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toBe(`${MEMORIES_PAGE}?${preserved}`);

      visit(successorUrl);
      await userEvent.click(
        dialog().getByRole('button', { name: 'Close', exact: true })
      );

      await expect.element(dialog()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toBe(`${MEMORIES_PAGE}?${preserved}`);

      await userEvent.click(statusFilter());

      await expect
        .element(page.getByRole('menuitemcheckbox', { name: 'Approved' }))
        .toBeVisible();
    });

    test.each([
      { verb: 'approves', button: 'memory-approve-btn', stage: 'Approved' },
      { verb: 'rejects', button: 'memory-reject-btn', stage: 'Rejected' },
    ])(
      'an admin $verb an Unprocessed memory from its panel',
      async ({ button, stage }) => {
        const { lists } = serveMemories(ADMIN, { memories: [UNPROCESSED] });
        const server = serveEntity('contextCenter/memories', UNPROCESSED);

        await openMemoriesPage();
        await userEvent.click(row(UNPROCESSED));

        await expect
          .element(dialog().getByTestId('memory-lifecycle-status'))
          .toHaveTextContent('Unprocessed');
        await expect
          .element(dialog().getByTestId('memory-approve-btn'))
          .toBeVisible();
        await expect
          .element(dialog().getByTestId('memory-reject-btn'))
          .toBeVisible();

        const listed = lists.length;
        await userEvent.click(dialog().getByTestId(button));

        await expect
          .poll(() => server.patches)
          .toEqual([
            [
              { op: 'test', path: '/updatedAt', value: UNPROCESSED.updatedAt },
              { op: 'replace', path: '/entityStatus', value: stage },
            ],
          ]);
        await expect.element(dialog()).not.toBeInTheDocument();
        await expect.poll(() => lists.length).toBeGreaterThan(listed);
        // The dialog unmounts a moment before the page drops ?memory= from the URL.
        await expect.poll(currentUrl).toBe(MEMORIES_PAGE);
      }
    );
  }
);
