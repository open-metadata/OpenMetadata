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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import {
  EntityStatus,
  GlossaryTerm,
  ProviderType,
} from '../../../generated/entity/data/glossaryTerm';
import { getMemoryDerivations } from '../../../rest/contextMemoryAPI';
import { getGlossaryTermsById } from '../../../rest/glossaryAPI';
import {
  listTasks,
  resolveTask,
  Task,
  TaskEntityStatus,
} from '../../../rest/tasksAPI';
import {
  useDecideProposal,
  useGlossaryProposal,
  useTermApprovalTasks,
  useTermDerivations,
} from './useGlossaryProposals';

jest.mock('../../../rest/glossaryAPI', () => ({
  getGlossaryTermsById: jest.fn(),
}));

jest.mock('../../../rest/contextMemoryAPI', () => ({
  ...jest.requireActual('../../../rest/contextMemoryAPI'),
  getMemoryDerivations: jest.fn(),
}));

jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  listTasks: jest.fn(),
  resolveTask: jest.fn(),
}));

const aiDraft = {
  id: 'ai-id',
  name: 'Churn Risk',
  fullyQualifiedName: 'Customers.Churn Risk',
  provider: ProviderType.Automation,
  entityStatus: EntityStatus.InReview,
} as GlossaryTerm;

const personDraft = {
  id: 'person-id',
  name: 'Escrow',
  fullyQualifiedName: 'Customers.Escrow',
  entityStatus: EntityStatus.InReview,
} as GlossaryTerm;

const approvedTerm = {
  id: 'approved-id',
  name: 'Revenue',
  fullyQualifiedName: 'Customers.Revenue',
  entityStatus: EntityStatus.Approved,
} as GlossaryTerm;

const derivation = {
  entity: { id: 'ai-id', type: 'glossaryTerm' },
  memory: { id: 'memory-id', type: 'contextMemory' },
  evidence: { confidence: 0.9, reasons: ['A metric'] },
};

const approvalTask = {
  id: 'task-id',
  about: { fullyQualifiedName: 'Customers.Escrow', type: 'glossaryTerm' },
  assignees: [{ id: 'reviewer-id', type: 'user' }],
} as Task;

const aiTask = {
  ...approvalTask,
  id: 'ai-task-id',
  about: { fullyQualifiedName: 'Customers.Churn Risk', type: 'glossaryTerm' },
} as Task;

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider
    client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    {children}
  </QueryClientProvider>
);

let terms: GlossaryTerm[];

describe('useGlossaryProposals', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    terms = [aiDraft, personDraft, approvedTerm];
    (getGlossaryTermsById as jest.Mock).mockImplementation(async (id: string) =>
      terms.find((term) => term.id === id)
    );
    (getMemoryDerivations as jest.Mock).mockResolvedValue([derivation]);
    (listTasks as jest.Mock).mockResolvedValue({
      data: [aiTask, approvalTask],
    });
  });

  it('opens an AI proposal with its evidence and approval request', async () => {
    const { result } = renderHook(() => useGlossaryProposal('ai-id'), {
      wrapper,
    });

    await waitFor(() => expect(result.current?.approvalTask).toEqual(aiTask));

    expect(result.current?.source).toBe('ai');
    expect(result.current?.derivation).toEqual(derivation);
    expect(getGlossaryTermsById).toHaveBeenCalledWith('ai-id', {
      fields: 'reviewers,parent',
    });
    expect(listTasks).toHaveBeenCalledWith(
      expect.objectContaining({ aboutEntityIds: 'ai-id' }),
      undefined
    );
  });

  it('opens nothing for a decided term, and asks for nothing without one', async () => {
    const { result } = renderHook(
      () => ({
        decided: useGlossaryProposal('approved-id'),
        none: useGlossaryProposal(undefined),
      }),
      { wrapper }
    );

    await waitFor(() => expect(getGlossaryTermsById).toHaveBeenCalledTimes(1));

    expect(result.current.decided).toBeUndefined();
    expect(result.current.none).toBeUndefined();
  });

  it('finds the approval request for a term whose name contains a comma', async () => {
    const term = {
      ...personDraft,
      fullyQualifiedName: 'Customers.Revenue, net',
    };
    terms = [term];
    const task = {
      ...approvalTask,
      about: {
        ...approvalTask.about,
        fullyQualifiedName: term.fullyQualifiedName,
      },
    };
    (listTasks as jest.Mock).mockResolvedValue({ data: [task] });
    const { result } = renderHook(() => useGlossaryProposal(term.id), {
      wrapper,
    });

    await waitFor(() => expect(result.current?.approvalTask).toEqual(task));
  });

  it('still opens an AI proposal when the caller may not read memories', async () => {
    (getMemoryDerivations as jest.Mock).mockRejectedValue(new Error('403'));
    const { result } = renderHook(() => useGlossaryProposal('ai-id'), {
      wrapper,
    });

    await waitFor(() => expect(result.current?.term.id).toBe('ai-id'));

    expect(result.current?.derivation).toBeUndefined();
  });

  it('still opens a proposal when its approval request cannot be loaded', async () => {
    (listTasks as jest.Mock).mockRejectedValue(new Error('500'));
    const { result } = renderHook(() => useGlossaryProposal('person-id'), {
      wrapper,
    });

    await waitFor(() => expect(result.current?.term.id).toBe('person-id'));

    expect(result.current?.approvalTask).toBeUndefined();
  });

  it('decides AI and person proposals through their approval requests', async () => {
    (resolveTask as jest.Mock).mockImplementation(async (taskId: string) => ({
      id: taskId,
      status: TaskEntityStatus.Approved,
    }));
    const { result } = renderHook(() => useDecideProposal(), { wrapper });

    const decisions: boolean[] = [];
    await act(async () => {
      decisions.push(
        await result.current(
          { term: aiDraft, source: 'ai', approvalTask: aiTask },
          EntityStatus.Approved
        ),
        await result.current(
          { term: personDraft, source: 'person', approvalTask },
          EntityStatus.Rejected,
          'Duplicate'
        )
      );
    });

    expect(decisions).toEqual([true, true]);
    expect(resolveTask).toHaveBeenCalledWith(
      'ai-task-id',
      expect.objectContaining({ newValue: 'approved' })
    );
    expect(resolveTask).toHaveBeenCalledWith(
      'task-id',
      expect.objectContaining({ comment: 'Duplicate', newValue: 'rejected' })
    );
  });

  it('decides no proposal before its approval request opens', async () => {
    const { result } = renderHook(() => useDecideProposal(), { wrapper });

    await expect(
      result.current({ term: aiDraft, source: 'ai' }, EntityStatus.Approved)
    ).rejects.toThrow();
    expect(resolveTask).not.toHaveBeenCalled();
  });

  it('keeps a proposal pending while its request waits for other reviewers', async () => {
    (resolveTask as jest.Mock).mockResolvedValue({
      id: 'task-id',
      status: TaskEntityStatus.Open,
    });
    const { result } = renderHook(() => useDecideProposal(), { wrapper });

    let isSettled = true;
    await act(async () => {
      isSettled = await result.current(
        { term: personDraft, source: 'person', approvalTask },
        EntityStatus.Approved
      );
    });

    expect(isSettled).toBe(false);
  });

  it('reads the evidence of many table rows in chunks the API accepts', async () => {
    const termIds = Array.from({ length: 101 }, (_, index) => `ai-${index}`);
    (getMemoryDerivations as jest.Mock).mockImplementation(
      async (_entityType: string, chunk: string[]) => {
        if (chunk.length > 100) {
          throw new Error('The derivations API accepts at most 100 IDs');
        }

        return chunk.map((id) => ({
          ...derivation,
          entity: { id, type: 'glossaryTerm' },
        }));
      }
    );

    const { result } = renderHook(() => useTermDerivations(termIds), {
      wrapper,
    });

    await waitFor(() => expect(result.current).toHaveLength(101));

    expect(getMemoryDerivations).toHaveBeenCalledTimes(2);
  });

  it('pages through every approval task so a large review queue is not truncated', async () => {
    (listTasks as jest.Mock)
      .mockResolvedValueOnce({
        data: Array.from({ length: 50 }, (_, i) => ({
          ...approvalTask,
          id: `newer-task-${i}`,
          about: {
            fullyQualifiedName: `Customers.Newer${i}`,
            type: 'glossaryTerm',
          },
        })),
        paging: { after: 'cursor-2' },
      })
      .mockResolvedValueOnce({
        data: [
          {
            ...approvalTask,
            id: 'oldest-task',
            about: {
              fullyQualifiedName: 'Customers.Escrow',
              type: 'glossaryTerm',
            },
          },
        ],
        paging: { after: null },
      });

    const { result } = renderHook(() => useGlossaryProposal('person-id'), {
      wrapper,
    });

    await waitFor(() => expect(listTasks).toHaveBeenCalledTimes(2));

    expect(result.current?.approvalTask?.id).toBe('oldest-task');
    expect((listTasks as jest.Mock).mock.calls[0][0]).toEqual(
      expect.objectContaining({ after: undefined })
    );
    expect((listTasks as jest.Mock).mock.calls[1][0]).toEqual(
      expect.objectContaining({ after: 'cursor-2' })
    );
  });

  describe('useTermApprovalTasks', () => {
    const tasksFor = async ({
      aboutEntityIds,
    }: {
      aboutEntityIds: string;
    }) => ({
      data: aboutEntityIds.split(',').map((id) => ({ id: `task-${id}` })),
    });
    const idsRequested = () =>
      (listTasks as jest.Mock).mock.calls.map(
        ([params]) => params.aboutEntityIds
      );

    it('reads each page of ids once, with the table fields and a limit of 50', async () => {
      (listTasks as jest.Mock).mockImplementation(tasksFor);
      const pages = [
        Array.from({ length: 50 }, (_, index) => `term-${index}`),
        ['term-50'],
      ];

      const { result } = renderHook(() => useTermApprovalTasks(pages), {
        wrapper,
      });

      await waitFor(() => expect(result.current.tasks).toHaveLength(51));

      expect(
        idsRequested().map((ids: string) => ids.split(',').length)
      ).toEqual([50, 1]);
      expect((listTasks as jest.Mock).mock.calls[0][0]).toEqual(
        expect.objectContaining({
          status: TaskEntityStatus.Open,
          limit: 50,
          fields: 'about,assignees,createdBy',
        })
      );
      expect((listTasks as jest.Mock).mock.calls[0][1]).toBeInstanceOf(
        AbortSignal
      );
    });

    it('reads only the new page when a term is expanded or more rows load', async () => {
      (listTasks as jest.Mock).mockImplementation(tasksFor);
      const { result, rerender } = renderHook(
        ({ pages }: { pages: string[][] }) => useTermApprovalTasks(pages),
        { initialProps: { pages: [['a', 'b']] }, wrapper }
      );
      await waitFor(() => expect(result.current.tasks).toHaveLength(2));

      rerender({ pages: [['a', 'b'], ['child']] });
      await waitFor(() => expect(result.current.tasks).toHaveLength(3));

      expect(idsRequested()).toEqual(['a,b', 'child']);
    });

    it('keeps at most four reads in flight', async () => {
      let inFlight = 0;
      let peak = 0;
      const releases: Array<() => void> = [];
      (listTasks as jest.Mock).mockImplementation(
        (params: { aboutEntityIds: string }) => {
          inFlight += 1;
          peak = Math.max(peak, inFlight);

          return new Promise((resolve) =>
            releases.push(() => {
              inFlight -= 1;
              resolve(tasksFor(params));
            })
          );
        }
      );
      const pages = Array.from({ length: 10 }, (_, index) => [`term-${index}`]);

      const { result } = renderHook(() => useTermApprovalTasks(pages), {
        wrapper,
      });

      await waitFor(() => expect(releases).toHaveLength(4));
      for (let released = 0; released < pages.length; released += 1) {
        await waitFor(() => expect(releases.length).toBeGreaterThan(0));
        await act(async () => releases.shift()?.());
      }
      await waitFor(() => expect(result.current.tasks).toHaveLength(10));

      expect(peak).toBe(4);
    });

    it('shows a re-keyed page the requests its rows had until its own read lands', async () => {
      (listTasks as jest.Mock).mockImplementation(
        async ({ aboutEntityIds }: { aboutEntityIds: string }) => ({
          data: aboutEntityIds
            .split(',')
            .map((id) => ({ id: `task-${id}`, about: { id } })),
        })
      );
      const client = new QueryClient({
        defaultOptions: { queries: { retry: false } },
      });
      const { result, rerender } = renderHook(
        ({ pages }: { pages: string[][] }) => useTermApprovalTasks(pages),
        {
          initialProps: { pages: [['a', 'b', 'c']] },
          wrapper: ({ children }: { children: ReactNode }) => (
            <QueryClientProvider client={client}>
              {children}
            </QueryClientProvider>
          ),
        }
      );
      await waitFor(() => expect(result.current.tasks).toHaveLength(3));

      (listTasks as jest.Mock).mockImplementation(() => new Promise(() => {}));
      rerender({ pages: [['b', 'c']] });

      expect(result.current.isPlaceholderData).toBe(true);
      expect(result.current.tasks.map((task) => task.id)).toEqual([
        'task-b',
        'task-c',
      ]);
    });

    it('asks for nothing while no row awaits review', () => {
      const { result } = renderHook(() => useTermApprovalTasks([]), {
        wrapper,
      });

      expect(result.current.tasks).toEqual([]);
      expect(listTasks).not.toHaveBeenCalled();
    });

    it('rereads the requests when the proposals are refreshed', async () => {
      const client = new QueryClient({
        defaultOptions: { queries: { retry: false } },
      });
      const { result } = renderHook(
        () => useTermApprovalTasks([['person-id']]),
        {
          wrapper: ({ children }: { children: ReactNode }) => (
            <QueryClientProvider client={client}>
              {children}
            </QueryClientProvider>
          ),
        }
      );

      await waitFor(() => expect(result.current.tasks).toHaveLength(2));

      (listTasks as jest.Mock).mockResolvedValue({ data: [aiTask] });
      await act(() =>
        client.invalidateQueries({
          queryKey: ['governance', 'glossaryProposals'],
        })
      );

      await waitFor(() => expect(result.current.tasks).toEqual([aiTask]));
    });

    it('reports a failed read', async () => {
      (listTasks as jest.Mock).mockRejectedValue(new Error('Tasks error'));

      const { result } = renderHook(() => useTermApprovalTasks([['a']]), {
        wrapper,
      });

      await waitFor(() =>
        expect(result.current.error?.message).toBe('Tasks error')
      );
    });
  });
});
