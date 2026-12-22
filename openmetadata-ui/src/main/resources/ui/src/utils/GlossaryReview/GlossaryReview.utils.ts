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
import { chunk } from 'lodash';
import { PAGE_SIZE_LARGE } from '../../constants/constants';
import { EntityType } from '../../enums/entity.enum';
import { MemoryDerivation } from '../../generated/entity/context/memoryDerivation';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../generated/entity/data/glossaryTerm';
import { User } from '../../generated/entity/teams/user';
import { EntityReference } from '../../generated/type/entityReference';
import {
  listTasks,
  ListTasksParams,
  Task,
  TaskCategory,
  TaskEntityStatus,
  TaskEntityType,
} from '../../rest/tasksAPI';
import {
  getGlossaryEntityLink,
  isAiGeneratedDraft,
  permissionForApproveOrReject,
  updateGlossaryTermStatus,
} from '../GlossaryPureUtils';
import { GlossaryProposal, ProposalSource } from './GlossaryReview.types';

export const PENDING_REVIEW_STATUSES = [
  EntityStatus.Draft,
  EntityStatus.InReview,
];

/** Every open approval request matching the filter, across all pages. */
export const listOpenApprovalTasks = async (
  filter: Pick<
    ListTasksParams,
    'aboutEntity' | 'aboutEntityIds' | 'fields' | 'workflowDefinitionName'
  >,
  signal?: AbortSignal
): Promise<Task[]> => {
  const tasks: Task[] = [];
  let after: string | undefined;
  do {
    const { data, paging } = await listTasks(
      {
        ...filter,
        status: TaskEntityStatus.Open,
        category: TaskCategory.Approval,
        type: TaskEntityType.RequestApproval,
        limit: PAGE_SIZE_LARGE,
        after,
      },
      signal
    );
    tasks.push(...data);
    after = paging?.after;
  } while (after);

  return tasks;
};

/** Who proposed a term, or nothing once a person has decided it. */
export const getProposalSource = (
  term: Pick<GlossaryTerm, 'entityStatus' | 'provider'>
): ProposalSource | undefined => {
  if (isAiGeneratedDraft(term)) {
    return 'ai';
  }

  return term.entityStatus &&
    PENDING_REVIEW_STATUSES.includes(term.entityStatus)
    ? 'person'
    : undefined;
};

const indexBy = <T>(items: T[], key: (item: T) => string | undefined) =>
  new Map(
    items.flatMap((item) => {
      const id = key(item);

      return id ? [[id, item] as const] : [];
    })
  );

/**
 * The terms still awaiting review, each with what explains it: evidence or an approval task. They
 * keep the server's order: AI agents' proposals first, then people's.
 */
export const toProposals = (
  terms: GlossaryTerm[],
  derivations: MemoryDerivation[],
  approvalTasks: Task[]
): GlossaryProposal[] => {
  const derivationByTerm = indexBy(derivations, (item) => item.entity.id);
  const taskByTerm = indexBy(
    approvalTasks,
    (task) => task.about?.fullyQualifiedName
  );

  return terms.flatMap((term) => {
    const source = getProposalSource(term);

    return source
      ? [
          {
            term,
            source,
            derivation: derivationByTerm.get(term.id),
            approvalTask: taskByTerm.get(term.fullyQualifiedName ?? ''),
          },
        ]
      : [];
  });
};

/** A loaded row of the terms table: a term, whose children are rows too. */
type TermRow = Pick<
  GlossaryTerm,
  'id' | 'entityStatus' | 'provider' | 'fullyQualifiedName'
> & {
  children?: unknown[];
};

const isPendingReview = (row: TermRow) =>
  Boolean(
    row.entityStatus && PENDING_REVIEW_STATUSES.includes(row.entityStatus)
  );

/** The ids of the AI drafts among the terms a table has loaded, nested ones included. */
export const collectAiDraftIds = (rows: TermRow[]): string[] =>
  rows.flatMap((row) => [
    ...(getProposalSource(row) === 'ai' ? [row.id] : []),
    ...collectAiDraftIds((row.children ?? []) as TermRow[]),
  ]);

/**
 * The ids of the loaded rows awaiting review, one page per run of 50 rows of a sibling list, cut by
 * position before filtering. Deciding a row, expanding a term or loading more rows changes only the
 * pages whose rows changed, so the requests already made for the others are not repeated.
 * ADR:2026-12-10-glossary-terms-table-reads-approval-tasks-in-50-row-pages-four-at-a-time
 */
export const chunkPendingReviewIds = (rows: TermRow[]): string[][] => [
  ...chunk(rows, PAGE_SIZE_LARGE)
    .map((page) => page.filter(isPendingReview).map((row) => row.id))
    .filter((page) => page.length > 0),
  ...rows.flatMap((row) =>
    chunkPendingReviewIds((row.children ?? []) as TermRow[])
  ),
];

const flattenRows = (rows: TermRow[]): TermRow[] =>
  rows.flatMap((row) => [
    row,
    ...flattenRows((row.children ?? []) as TermRow[]),
  ]);

/**
 * The ids of the loaded rows still shown as in review whose approval request was open before and
 * is not any more: someone else or the workflow decided them, so their status needs a fresh read.
 */
export const findTermsDecidedElsewhere = (
  previousTaskLinks: ReadonlySet<string>,
  tasksByTerm: Record<string, Task[]>,
  rows: TermRow[]
): string[] =>
  flattenRows(rows)
    .filter((row) => {
      const link = getGlossaryEntityLink(row.fullyQualifiedName ?? '');

      return (
        row.entityStatus === EntityStatus.InReview &&
        previousTaskLinks.has(link) &&
        !tasksByTerm[link]
      );
    })
    .map((row) => row.id);

/** Approval requests keyed by the entity link of the term each is about; others are dropped. */
export const groupApprovalTasksByTerm = (
  tasks: Task[]
): Record<string, Task[]> =>
  tasks.reduce<Record<string, Task[]>>((acc, task) => {
    const termFqn = task.about?.fullyQualifiedName;
    if (task.about?.type === EntityType.GLOSSARY_TERM && termFqn) {
      const entityLink = getGlossaryEntityLink(termFqn);
      acc[entityLink] = [...(acc[entityLink] ?? []), task];
    }

    return acc;
  }, {});

/**
 * The terms with these statuses applied. A top-level term whose new status the status filter
 * excludes leaves the list, as when it is decided from the table.
 */
export const withTermStatuses = <
  T extends Pick<GlossaryTerm, 'fullyQualifiedName' | 'entityStatus'> & {
    children?: unknown[];
  }
>(
  terms: T[],
  statuses: Array<[string, EntityStatus]>,
  selectedStatus: string[]
): T[] => {
  const updated = statuses.reduce(
    (acc, [fqn, status]) => updateGlossaryTermStatus(acc, fqn, status),
    terms
  );
  const hidden = new Set(
    statuses
      .filter(
        ([, status]) =>
          !selectedStatus.includes('all') && !selectedStatus.includes(status)
      )
      .map(([fqn]) => fqn)
  );

  return hidden.size
    ? updated.filter((term) => !hidden.has(term.fullyQualifiedName ?? ''))
    : updated;
};

/** The agent's confidence as a whole percentage, when it recorded one. */
export const getConfidencePercent = (derivation?: MemoryDerivation) => {
  const confidence = derivation?.evidence?.confidence;

  return confidence === undefined ? undefined : Math.round(confidence * 100);
};

/** Who wrote a person's proposal: its approval request's author, else the term's last editor. */
export const getRequestAuthor = (approvalTask?: Task, updatedBy?: string) =>
  approvalTask?.createdBy?.displayName ??
  approvalTask?.createdBy?.name ??
  updatedBy;

export const getProposalAuthor = (proposal: GlossaryProposal) =>
  getRequestAuthor(proposal.approvalTask, proposal.term.updatedBy);

/**
 * Whether the user decides this proposal: every proposal, an AI agent's included, is decided
 * through its approval request, so no one decides one before the approval workflow opens it.
 */
export const canDecideProposal = (
  proposal: GlossaryProposal,
  user: User | undefined
) => {
  if (!proposal.approvalTask || !user) {
    return false;
  }
  const entityLink = getGlossaryEntityLink(
    proposal.term.fullyQualifiedName ?? ''
  );

  return permissionForApproveOrReject(
    { ...proposal.term, children: undefined },
    user,
    { [entityLink]: [proposal.approvalTask] }
  ).permission;
};

/**
 * The people a proposal waits on, named to everyone who cannot decide it: its approval request's
 * assignees, and no one before the request opens, since a reviewer cannot decide it either.
 */
export const getDeciders = (proposal: GlossaryProposal): EntityReference[] =>
  proposal.approvalTask?.assignees ?? [];
