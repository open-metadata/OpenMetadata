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
import {
  QueryClient,
  QueryKey,
  useQueries,
  useQuery,
  useQueryClient,
  UseQueryResult,
} from '@tanstack/react-query';
import { chunk, uniqBy } from 'lodash';
import { useCallback, useMemo } from 'react';
import { PAGE_SIZE_LARGE } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { MemoryDerivation } from '../../../generated/entity/context/memoryDerivation';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { queryClient } from '../../../queryClient';
import {
  getMemoryDerivations,
  MAX_DERIVATION_ENTITIES,
} from '../../../rest/contextMemoryAPI';
import { getGlossaryTermsById } from '../../../rest/glossaryAPI';
import { resolveTask, Task, TaskResolutionType } from '../../../rest/tasksAPI';
import {
  GlossaryProposal,
  ProposalDecision,
} from '../../../utils/GlossaryReview/GlossaryReview.types';
import {
  getProposalSource,
  listOpenApprovalTasks,
  toProposals,
} from '../../../utils/GlossaryReview/GlossaryReview.utils';
import { isTaskPendingFurtherApproval } from '../../../utils/TaskNavigationUtils';

export const GLOSSARY_PROPOSALS_QUERY_KEY = ['governance', 'glossaryProposals'];

/** Refreshes every review view after a term is created, edited or decided outside the panel. */
export const refreshGlossaryProposals = () =>
  queryClient.invalidateQueries({ queryKey: GLOSSARY_PROPOSALS_QUERY_KEY });

/** Settles a proposal; false when the approval still waits for other reviewers. */
export type DecideProposal = (
  proposal: GlossaryProposal,
  decision: ProposalDecision,
  comment?: string
) => Promise<boolean>;

const NO_DERIVATIONS: MemoryDerivation[] = [];
const NO_TASKS: Task[] = [];
const TERM_TABLE_TASK_FIELDS = 'about,assignees,createdBy';

// One request per page of terms keeps each read within the page size, however many rows are loaded.
const listTermApprovalTasks = (termIds: string[], fields: string) =>
  Promise.all(
    chunk(termIds, PAGE_SIZE_LARGE).map((ids) =>
      listOpenApprovalTasks({ aboutEntityIds: ids.join(','), fields })
    )
  ).then((tasks) => tasks.flat());

// A proposal in review, an AI agent's or a person's, has an approval request.
const getApprovalTasks = async (terms: GlossaryTerm[]) => {
  const inReview = terms
    .filter((term) => term.entityStatus === EntityStatus.InReview)
    .map((term) => term.id);
  if (inReview.length === 0) {
    return [];
  }

  return listTermApprovalTasks(inReview, 'about,assignees,createdBy,comments');
};

// The evidence is an extra: a caller who may not read memories still reviews the terms.
const getTermDerivations = (termIds: string[]) =>
  Promise.all(
    chunk(termIds, MAX_DERIVATION_ENTITIES).map((ids) =>
      getMemoryDerivations(EntityType.GLOSSARY_TERM, ids).catch(() => [])
    )
  ).then((derivations) => derivations.flat());

const toExplainedProposals = async (terms: GlossaryTerm[]) => {
  // A proposal lists even when its approval request is missing or unreadable; it then offers no decision.
  const [derivations, approvalTasks] = await Promise.all([
    getTermDerivations(
      terms
        .filter((term) => getProposalSource(term) === 'ai')
        .map((term) => term.id)
    ),
    getApprovalTasks(terms).catch((): Task[] => []),
  ]);

  return toProposals(terms, derivations, approvalTasks);
};

// A term read on its own carries the reviewers it inherits, as the listing does.
const fetchProposal = async (termId: string) => {
  const term = await getGlossaryTermsById(termId, {
    fields: 'reviewers,parent',
  });
  const [proposal] = await toExplainedProposals([term]);

  return proposal ?? null;
};

// The approval workflow owns a proposal's status, so only its approval request decides it.
const settle = async (
  proposal: GlossaryProposal,
  decision: ProposalDecision,
  comment?: string
) => {
  if (!proposal.approvalTask) {
    throw new Error('A proposal is decided through its approval request');
  }
  const isApproval = decision === EntityStatus.Approved;
  const task = await resolveTask(String(proposal.approvalTask.id), {
    comment,
    newValue: isApproval ? 'approved' : 'rejected',
    resolutionType: isApproval
      ? TaskResolutionType.Approved
      : TaskResolutionType.Rejected,
  });

  return !isTaskPendingFurtherApproval(task);
};

/** One proposal wherever its page is, such as the term page it heads. */
export const useGlossaryProposal = (termId?: string) => {
  const { data } = useQuery({
    enabled: Boolean(termId),
    queryFn: () => fetchProposal(termId ?? ''),
    queryKey: [...GLOSSARY_PROPOSALS_QUERY_KEY, 'proposal', termId],
  });

  return data ?? undefined;
};

/** Settles a proposal, then refreshes every view of the review queue. */
export const useDecideProposal = (): DecideProposal => {
  const client = useQueryClient();

  return useCallback<DecideProposal>(
    async (proposal, decision, comment) => {
      const isSettled = await settle(proposal, decision, comment);
      await client.invalidateQueries({
        queryKey: GLOSSARY_PROPOSALS_QUERY_KEY,
      });

      return isSettled;
    },
    [client]
  );
};

/** Why an AI agent proposed each of these terms, for the rows a table shows. */
export const useTermDerivations = (termIds: string[]) => {
  const ids = useMemo(() => [...termIds].sort(), [termIds]);
  const { data } = useQuery({
    enabled: ids.length > 0,
    queryFn: () => getTermDerivations(ids),
    queryKey: [...GLOSSARY_PROPOSALS_QUERY_KEY, 'derivations', ids],
  });

  return data ?? NO_DERIVATIONS;
};

const APPROVAL_TASKS_SEGMENT = 'approvalTasks';

export const APPROVAL_TASKS_QUERY_KEY = [
  ...GLOSSARY_PROPOSALS_QUERY_KEY,
  APPROVAL_TASKS_SEGMENT,
];

/** Whether a query is one of the terms table's pages of approval requests. */
export const isApprovalTasksQuery = (queryKey: QueryKey) =>
  queryKey[GLOSSARY_PROPOSALS_QUERY_KEY.length] === APPROVAL_TASKS_SEGMENT;

// A table with many loaded pages must not open one request per page at once.
// ADR:2026-12-10-glossary-terms-table-reads-approval-tasks-in-50-row-pages-four-at-a-time
const MAX_PARALLEL_TASK_READS = 4;
let activeTaskReads = 0;
const queuedTaskReads: Array<() => void> = [];

const acquireTaskReadSlot = () => {
  if (activeTaskReads < MAX_PARALLEL_TASK_READS) {
    activeTaskReads += 1;

    return Promise.resolve();
  }

  return new Promise<void>((resolve) => queuedTaskReads.push(resolve));
};

// A freed slot passes straight to the next queued read, so the count never goes over the cap.
const releaseTaskReadSlot = () => {
  const next = queuedTaskReads.shift();
  if (next) {
    next();
  } else {
    activeTaskReads -= 1;
  }
};

export const withTaskReadSlot = async <T>(read: () => Promise<T>) => {
  await acquireTaskReadSlot();
  try {
    return await read();
  } finally {
    releaseTaskReadSlot();
  }
};

export interface TermApprovalTasks {
  tasks: Task[];
  error: Error | null;
  /** True while a page still shows requests read before, its own or its rows' from other pages. */
  isPlaceholderData: boolean;
  isFetching: boolean;
}

const combineApprovalTaskReads = (
  results: UseQueryResult<Task[]>[]
): TermApprovalTasks => ({
  tasks: uniqBy(
    results.flatMap((result) => result.data ?? NO_TASKS),
    'id'
  ),
  error: results.find((result) => result.error)?.error ?? null,
  isPlaceholderData: results.some((result) => result.isPlaceholderData),
  isFetching: results.some((result) => result.isFetching),
});

// A re-keyed page is a new query with no data of its own, so `keepPreviousData` has nothing to give;
// the requests its rows had on their old pages stand in until its read lands.
const getCachedTasksAbout = (client: QueryClient, ids: string[]) => {
  const idSet = new Set(ids);

  return uniqBy(
    client
      .getQueriesData<Task[]>({ queryKey: APPROVAL_TASKS_QUERY_KEY })
      .flatMap(([, tasks]) => tasks ?? NO_TASKS)
      .filter((task) => idSet.has(task.about?.id ?? '')),
    'id'
  );
};

/**
 * The open approval requests of the rows a table shows, one query per page of ids, so rows added by
 * expanding a term or loading more are read without reading the earlier pages again. Under the
 * proposals key, so a new or edited term anywhere refetches them; refetched on focus so a request
 * the workflow or another reviewer settled meanwhile drops out.
 */
export const useTermApprovalTasks = (
  idPages: string[][]
): TermApprovalTasks => {
  const client = useQueryClient();

  return useQueries({
    queries: idPages.map((ids) => ({
      queryKey: [...APPROVAL_TASKS_QUERY_KEY, ids],
      queryFn: ({ signal }: { signal: AbortSignal }) =>
        withTaskReadSlot(() =>
          listOpenApprovalTasks(
            { aboutEntityIds: ids.join(','), fields: TERM_TABLE_TASK_FIELDS },
            signal
          )
        ),
      // Always set, so a page waiting for its read (or a free slot) counts as placeholder data.
      placeholderData: (previous?: Task[]) =>
        previous ?? getCachedTasksAbout(client, ids),
      refetchOnWindowFocus: true,
    })),
    combine: combineApprovalTaskReads,
  });
};
