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
 * A memory conflict review on the Memories page, from the Needs review card to
 * the decision. What each decision does to the two memories, and who may make
 * it, is covered by ContextMemoryConflictReviewIT.
 */
import { ToastProvider } from '@openmetadata/ui-core-components';
import { QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { ReactNode } from 'react';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResolveTask } from '../../../../generated/api/tasks/resolveTask';
import {
  ContextMemory,
  ContextMemoryStatus,
  EntityReference,
} from '../../../../generated/entity/context/contextMemory';
import {
  Task,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../../generated/entity/tasks/task';
import { queryClient } from '../../../../queryClient';
import {
  MEMORIES_API,
  memoryId,
  memoryOf,
  serveMemories,
  userRef,
} from '../../../../test/browser/fixtures/contextMemories';
import { uid } from '../../../../test/browser/fixtures/entities';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { renderApp } from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';

const CONFLICT_REASON = 'Five orders against three orders';
const GOVERNANCE_BOT: EntityReference = {
  id: uid('0a8f0c1e', 90),
  name: 'governance-bot',
  type: 'bot',
};

const referenceTo = (memory: ContextMemory): EntityReference => ({
  id: memory.id,
  type: 'contextMemory',
  name: memory.name,
  fullyQualifiedName: memory.fullyQualifiedName,
});

/** An Approved memory and a Draft that contradicts it, as the server holds them in review. */
const conflictOf = (reviewedOwner: Persona, disputedOwner: Persona) => {
  const disputed = memoryOf(
    'review_five',
    userRef(disputedOwner),
    memoryId(11),
    {
      title: 'Customers need five orders',
      question: 'Who qualifies as a customer?',
      answer: 'A customer has at least five completed orders.',
    }
  );
  const reviewed = memoryOf(
    'review_three',
    userRef(reviewedOwner),
    memoryId(12),
    {
      title: 'Customers need three orders',
      question: 'Who qualifies as a customer?',
      answer: 'A customer has at least three completed orders.',
      entityStatus: ContextMemoryStatus.Draft,
      disputes: [{ memory: referenceTo(disputed), reason: CONFLICT_REASON }],
    }
  );

  return { disputed, reviewed };
};

/** MemoryConflictReviewTasks#reviewTask: the task names both memories only by reference. */
const reviewTaskOf = (
  reviewed: ContextMemory,
  disputed: ContextMemory
): Task => ({
  id: uid('0a8f0c1e', 80),
  name: 'review_conflicting_memory',
  displayName: 'Review conflicting memory',
  category: TaskCategory.Review,
  type: TaskType.MemoryConflictReview,
  status: TaskStatus.Open,
  about: referenceTo(reviewed),
  assignees: [...(reviewed.owners ?? []), ...(disputed.owners ?? [])],
  createdBy: GOVERNANCE_BOT,
  createdAt: 1_778_756_959_299,
  payload: {
    disputes: [
      { memory: referenceTo(disputed), detectedAt: 1_778_756_959_299 },
    ],
  },
});

/**
 * The open reviews (`/tasks` for an admin, `/tasks/assigned` for anyone
 * else), each memory by id, and the resolve call: `refuse` answers the next
 * resolves with a 403 as PolicyEvaluator does; a resolve that succeeds closes
 * the task, so the next list leaves it out.
 */
const serveConflictReview = (
  persona: Persona,
  memories: ContextMemory[],
  review: Task
) => {
  const listed: URL[] = [];
  const resolves: ResolveTask[] = [];
  let refusals = 0;
  let open = [review];
  const listReviews = ({ request }: { request: Request }) => {
    const url = new URL(request.url);
    if (url.searchParams.get('type') !== TaskType.MemoryConflictReview) {
      return HttpResponse.json({ data: [], paging: { total: 0 } });
    }
    listed.push(url);

    return HttpResponse.json({ data: open, paging: { total: open.length } });
  };

  worker.use(
    http.get(
      persona.user.isAdmin ? '/api/v1/tasks' : '/api/v1/tasks/assigned',
      listReviews
    ),
    http.get(`${MEMORIES_API}/:id`, ({ params }) => {
      const memory = memories.find(({ id }) => id === params.id);

      return memory
        ? HttpResponse.json(memory)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.post('/api/v1/tasks/:id/resolve', async ({ params, request }) => {
      resolves.push((await request.json()) as ResolveTask);
      if (refusals > 0) {
        refusals--;

        return HttpResponse.json(
          {
            code: 403,
            message: `Principal: CatalogPrincipal{name='${persona.user.name}'} operations [EditStatus] not allowed`,
          },
          { status: 403 }
        );
      }
      const body = resolves.at(-1);
      open = open.filter(({ id }) => id !== params.id);

      return HttpResponse.json({
        ...review,
        status:
          body?.resolutionType === 'Approved'
            ? TaskStatus.Approved
            : TaskStatus.Rejected,
      });
    })
  );

  return {
    listed,
    resolves,
    refuseNext: () => {
      refusals++;
    },
  };
};

/**
 * As App.tsx mounts it: the toast host, and the app's own query client, which
 * the page invalidates directly to refresh the reviews once one is decided.
 */
const asTheAppMountsIt = {
  wrap: (app: ReactNode) => (
    <QueryClientProvider client={queryClient}>
      <ToastProvider />
      {app}
    </QueryClientProvider>
  ),
};

const compare = () => page.getByTestId('memory-compare-modal');
const reviewRow = (memory: ContextMemory) =>
  page.getByTestId(`memory-review-${memory.id}`);

const openNeedsReview = async (persona: Persona, memory: ContextMemory) => {
  await renderApp('/context-center/memories', persona.user, asTheAppMountsIt);

  await expect
    .element(page.getByTestId('memory-count-card-needs-review'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent('1');

  await userEvent.click(page.getByTestId('memory-count-card-needs-review'));

  await expect.element(reviewRow(memory)).toHaveTextContent(memory.title ?? '');
};

const comparedOf = (...memories: ContextMemory[]) =>
  memories.map(({ id, updatedAt }) => ({ id, contentUpdatedAt: updatedAt }));

describe(
  'Context Center memories: conflict review',
  suiteTimeout(90_000),
  () => {
    beforeEach(() => {
      queryClient.clear();
    });

    test('keeping the memory in review approves it, superseding the one it contradicts', async () => {
      const { disputed, reviewed } = conflictOf(ADMIN, ADMIN);
      serveMemories(ADMIN, { memories: [disputed, reviewed] });
      const server = serveConflictReview(
        ADMIN,
        [disputed, reviewed],
        reviewTaskOf(reviewed, disputed)
      );

      await openNeedsReview(ADMIN, reviewed);

      expect(Object.fromEntries(server.listed[0].searchParams)).toMatchObject({
        type: TaskType.MemoryConflictReview,
        status: TaskStatus.Open,
      });

      await userEvent.click(reviewRow(reviewed));

      await expect
        .element(compare().getByTestId('compare-current-title'))
        .toHaveTextContent(disputed.title ?? '');
      await expect
        .element(compare().getByTestId('compare-proposed-title'))
        .toHaveTextContent(reviewed.title ?? '');
      await expect
        .element(compare().getByTestId('diff-current-memory'))
        .toHaveTextContent(disputed.answer ?? '');
      await expect
        .element(compare().getByTestId('diff-proposed-memory'))
        .toHaveTextContent(reviewed.answer ?? '');
      await expect
        .element(compare().getByTestId('diff-row-memory'))
        .toHaveAttribute('data-changed', 'true');
      await expect
        .element(compare().getByTestId('compare-reason'))
        .toHaveTextContent(CONFLICT_REASON);

      await userEvent.click(compare().getByTestId('keep-reviewed-memory'));

      await expect
        .poll(() => server.resolves)
        .toEqual([
          {
            transitionId: 'approve',
            resolutionType: 'Approved',
            payload: { compared: comparedOf(reviewed, disputed) },
          },
        ]);
      await expect.element(compare()).not.toBeInTheDocument();
      await expect.element(reviewRow(reviewed)).not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('memory-count-card-needs-review'))
        .toHaveTextContent('0');
    });

    test('keeping the approved memory rejects the one in review', async () => {
      const { disputed, reviewed } = conflictOf(ADMIN, ADMIN);
      serveMemories(ADMIN, { memories: [disputed, reviewed] });
      const server = serveConflictReview(
        ADMIN,
        [disputed, reviewed],
        reviewTaskOf(reviewed, disputed)
      );

      await openNeedsReview(ADMIN, reviewed);
      await userEvent.click(reviewRow(reviewed));

      await expect
        .element(compare().getByTestId('diff-current-memory'))
        .toHaveTextContent(disputed.answer ?? '');

      await userEvent.click(compare().getByTestId('keep-approved-memories'));

      await expect
        .poll(() => server.resolves)
        .toEqual([
          {
            transitionId: 'reject',
            resolutionType: 'Rejected',
            payload: { compared: comparedOf(reviewed, disputed) },
          },
        ]);
      await expect.element(compare()).not.toBeInTheDocument();
      await expect.element(reviewRow(reviewed)).not.toBeInTheDocument();
    });

    test('a memory owner reviews the conflict but may not retire a claim they do not own', async () => {
      const { disputed, reviewed } = conflictOf(DATA_CONSUMER, DATA_STEWARD);
      serveMemories(DATA_CONSUMER, {
        memories: [disputed, reviewed],
        profiles: [DATA_STEWARD.user],
      });
      const server = serveConflictReview(
        DATA_CONSUMER,
        [disputed, reviewed],
        reviewTaskOf(reviewed, disputed)
      );
      server.refuseNext();

      await openNeedsReview(DATA_CONSUMER, reviewed);

      expect(server.listed[0].pathname).toBe('/api/v1/tasks/assigned');

      await userEvent.click(reviewRow(reviewed));

      await expect
        .element(compare().getByTestId('diff-current-memory'))
        .toHaveTextContent(disputed.answer ?? '');

      await userEvent.click(compare().getByTestId('keep-reviewed-memory'));

      await expect
        .element(
          page.getByText('operations [EditStatus] not allowed', {
            exact: false,
          })
        )
        .toBeVisible();
      await expect.element(compare()).toBeVisible();
      await expect
        .element(compare().getByTestId('keep-approved-memories'))
        .toBeEnabled();

      await userEvent.click(compare().getByTestId('keep-approved-memories'));

      await expect
        .poll(() => server.resolves.map(({ transitionId }) => transitionId))
        .toEqual(['approve', 'reject']);
      await expect.element(compare()).not.toBeInTheDocument();
      await expect.element(reviewRow(reviewed)).not.toBeInTheDocument();
    });
  }
);
