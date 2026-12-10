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
import { MemoryDerivation } from '../../generated/entity/context/memoryDerivation';
import {
  EntityStatus,
  GlossaryTerm,
  ProviderType,
} from '../../generated/entity/data/glossaryTerm';
import { User } from '../../generated/entity/teams/user';
import { Task } from '../../rest/tasksAPI';
import {
  canDecideProposal,
  chunkPendingReviewIds,
  collectAiDraftIds,
  findTermsDecidedElsewhere,
  getConfidencePercent,
  getDeciders,
  getProposalAuthor,
  getProposalSource,
  groupApprovalTasksByTerm,
  toProposals,
  withTermStatuses,
} from './GlossaryReview.utils';

const reviewer = { id: 'reviewer-id', name: 'karan', type: 'user' };
const author = { id: 'author-id', name: 'karthick', type: 'user' };

const term = (overrides: Partial<GlossaryTerm>): GlossaryTerm => ({
  id: 'term-id',
  name: 'Churn',
  fullyQualifiedName: 'Customers.Churn',
  description: 'Customers who cancel.',
  glossary: { id: 'glossary-id', type: 'glossary' },
  entityStatus: EntityStatus.Draft,
  updatedBy: 'karthick',
  ...overrides,
});

const aiDraft = term({ id: 'ai-id', provider: ProviderType.Automation });
const personDraft = term({
  id: 'person-id',
  fullyQualifiedName: 'Customers.Escrow',
  entityStatus: EntityStatus.InReview,
});
const approved = term({
  id: 'approved-id',
  entityStatus: EntityStatus.Approved,
});

const derivation: MemoryDerivation = {
  entity: { id: 'ai-id', type: 'glossaryTerm' },
  memory: { id: 'memory-id', type: 'contextMemory', name: 'churn' },
  evidence: {
    agent: 'Glossary Agent',
    confidence: 0.916,
    reasons: ['A metric'],
  },
};

const approvalTask = {
  id: 'task-id',
  about: { fullyQualifiedName: 'Customers.Escrow', type: 'glossaryTerm' },
  assignees: [reviewer],
  createdBy: { ...author, displayName: 'Karthick Sharan' },
} as unknown as Task;

const user = (id: string) => ({ id, name: id, email: `${id}@x.io` } as User);

describe('GlossaryReview utils', () => {
  it('tells an AI agent proposal from a person one, and neither once decided', () => {
    expect(getProposalSource(aiDraft)).toBe('ai');
    expect(getProposalSource(personDraft)).toBe('person');
    expect(getProposalSource(approved)).toBeUndefined();
    expect(
      getProposalSource({ ...aiDraft, entityStatus: EntityStatus.Rejected })
    ).toBeUndefined();
  });

  it('pairs each pending term with its evidence or its approval request', () => {
    const proposals = toProposals(
      [aiDraft, personDraft, approved],
      [derivation],
      [approvalTask]
    );

    expect(proposals.map((proposal) => proposal.term.id)).toEqual([
      'ai-id',
      'person-id',
    ]);
    expect(proposals[0].derivation).toBe(derivation);
    expect(proposals[1].approvalTask).toBe(approvalTask);
  });

  it('keeps the order the server pages proposals in', () => {
    const ai = term({ id: 'ai', provider: ProviderType.Automation });
    const first = term({ id: 'first', updatedAt: 1 });
    const second = term({ id: 'second', updatedAt: 2 });

    expect(
      toProposals([ai, first, second], [], []).map(
        (proposal) => proposal.term.id
      )
    ).toEqual(['ai', 'first', 'second']);
  });

  it('collects the AI drafts among the loaded rows, nested ones included', () => {
    const nested = { ...aiDraft, id: 'nested-ai' };

    expect(
      collectAiDraftIds([
        { ...approved, children: [nested, personDraft] },
        aiDraft,
      ])
    ).toEqual(['nested-ai', 'ai-id']);
  });

  it('reads the confidence as a whole percentage and the author from the request', () => {
    const [ai, person] = toProposals(
      [aiDraft, personDraft],
      [derivation],
      [approvalTask]
    );

    expect(getConfidencePercent(ai.derivation)).toBe(92);
    expect(getConfidencePercent(undefined)).toBeUndefined();
    expect(getProposalAuthor(person)).toBe('Karthick Sharan');
    expect(getProposalAuthor(ai)).toBe('karthick');
  });

  it('lets no one decide an AI proposal before its approval request opens', () => {
    const [ai] = toProposals([{ ...aiDraft, reviewers: [reviewer] }], [], []);

    expect(canDecideProposal(ai, user('reviewer-id'))).toBe(false);
    expect(canDecideProposal(ai, user('admin'))).toBe(false);
    expect(getDeciders(ai)).toEqual([]);
  });

  it('lets only the assignees of its approval request decide an AI proposal', () => {
    const admin = { id: 'admin-id', name: 'admin', type: 'user' };
    const [ai] = toProposals(
      [{ ...aiDraft, entityStatus: EntityStatus.InReview }],
      [],
      [
        {
          ...approvalTask,
          about: {
            fullyQualifiedName: 'Customers.Churn',
            type: 'glossaryTerm',
          },
          assignees: [admin],
        } as Task,
      ]
    );

    expect(canDecideProposal(ai, user('admin-id'))).toBe(true);
    expect(canDecideProposal(ai, user('reviewer-id'))).toBe(false);
    expect(getDeciders(ai)).toEqual([admin]);
  });

  it('lets only the assignees decide a proposal held by its approval request', () => {
    const [person] = toProposals([personDraft], [], [approvalTask]);

    expect(canDecideProposal(person, user('reviewer-id'))).toBe(true);
    expect(canDecideProposal(person, user('author-id'))).toBe(false);
    expect(canDecideProposal(person, undefined)).toBe(false);
    expect(getDeciders(person)).toEqual([reviewer]);
  });
});

describe('chunkPendingReviewIds', () => {
  const pending = (id: string, children?: unknown[]) => ({
    id,
    entityStatus: EntityStatus.InReview,
    children,
  });

  it('keeps the draft and in-review rows, one page per sibling list, nested ones included', () => {
    expect(
      chunkPendingReviewIds([
        pending('in-review', [
          { id: 'nested-draft', entityStatus: EntityStatus.Draft },
          { id: 'nested-approved', entityStatus: EntityStatus.Approved },
        ]),
        { id: 'approved', entityStatus: EntityStatus.Approved },
        { id: 'no-status' },
      ])
    ).toEqual([['in-review'], ['nested-draft']]);
  });

  it('cuts a long sibling list into pages of 50', () => {
    const rows = Array.from({ length: 51 }, (_, i) => pending(`t${i}`));

    expect(chunkPendingReviewIds(rows).map((page) => page.length)).toEqual([
      50, 1,
    ]);
  });

  it('leaves the earlier pages as they were when a term is expanded or more rows load', () => {
    const rows = Array.from({ length: 50 }, (_, i) => pending(`t${i}`));
    const before = chunkPendingReviewIds(rows);
    const expanded = chunkPendingReviewIds([
      { ...rows[0], children: [pending('child')] },
      ...rows.slice(1),
    ]);
    const loadedMore = chunkPendingReviewIds([...rows, pending('t50')]);

    expect(expanded).toEqual([...before, ['child']]);
    expect(loadedMore).toEqual([...before, ['t50']]);
  });

  it("changes only the decided row's page when a row in a long list is decided", () => {
    const rows = Array.from({ length: 60 }, (_, i) => pending(`t${i}`));
    const [firstPage, secondPage] = chunkPendingReviewIds(rows);
    const decided = rows.map((row, i) =>
      i === 3 ? { ...row, entityStatus: EntityStatus.Approved } : row
    );

    expect(chunkPendingReviewIds(decided)).toEqual([
      firstPage.filter((id) => id !== 't3'),
      secondPage,
    ]);
  });

  it('skips a run of 50 rows with nothing pending', () => {
    const approved = Array.from({ length: 50 }, (_, i) => ({
      id: `a${i}`,
      entityStatus: EntityStatus.Approved,
    }));

    expect(chunkPendingReviewIds([...approved, pending('late')])).toEqual([
      ['late'],
    ]);
  });
});

describe('findTermsDecidedElsewhere', () => {
  const link = (fqn: string) => `<#E::glossaryTerm::${fqn}>`;
  const row = (
    id: string,
    entityStatus: EntityStatus,
    children?: unknown[]
  ) => ({
    id,
    entityStatus,
    fullyQualifiedName: `G.${id}`,
    children,
  });
  const task = { id: 'task' } as Task;

  it('finds rows still shown in review whose open request dropped out', () => {
    expect(
      findTermsDecidedElsewhere(
        new Set([link('G.gone'), link('G.kept'), link('G.nested')]),
        { [link('G.kept')]: [task] },
        [
          row('gone', EntityStatus.InReview),
          row('kept', EntityStatus.InReview),
          row('parent', EntityStatus.Approved, [
            row('nested', EntityStatus.InReview),
          ]),
        ]
      )
    ).toEqual(['gone', 'nested']);
  });

  it('skips rows already decided here and rows that never had a request', () => {
    expect(
      findTermsDecidedElsewhere(new Set([link('G.decided')]), {}, [
        row('decided', EntityStatus.Approved),
        row('never', EntityStatus.InReview),
      ])
    ).toEqual([]);
  });
});

describe('withTermStatuses', () => {
  const terms = [
    {
      fullyQualifiedName: 'G.a',
      entityStatus: EntityStatus.InReview,
      children: [
        { fullyQualifiedName: 'G.a.b', entityStatus: EntityStatus.InReview },
      ],
    },
    { fullyQualifiedName: 'G.c', entityStatus: EntityStatus.InReview },
  ];

  it('applies each status wherever the term sits', () => {
    const updated = withTermStatuses(
      terms,
      [
        ['G.a.b', EntityStatus.Approved],
        ['G.c', EntityStatus.Rejected],
      ],
      ['all']
    );

    expect(updated[0].children?.[0]).toEqual(
      expect.objectContaining({ entityStatus: EntityStatus.Approved })
    );
    expect(updated[1].entityStatus).toBe(EntityStatus.Rejected);
  });

  it('drops a top-level term whose new status the filter excludes', () => {
    expect(
      withTermStatuses(
        terms,
        [['G.c', EntityStatus.Approved]],
        [EntityStatus.InReview]
      ).map((term) => term.fullyQualifiedName)
    ).toEqual(['G.a']);
  });
});

describe('groupApprovalTasksByTerm', () => {
  it('keys term requests by entity link and drops requests about other entities', () => {
    const first = {
      id: 'first',
      about: { type: 'glossaryTerm', fullyQualifiedName: 'Customers.Churn' },
    } as Task;
    const second = { ...first, id: 'second' } as Task;
    const onGlossary = {
      id: 'glossary-task',
      about: { type: 'glossary', fullyQualifiedName: 'Customers' },
    } as Task;

    expect(
      groupApprovalTasksByTerm([
        first,
        onGlossary,
        second,
        { id: 'no-about' } as Task,
      ])
    ).toEqual({ '<#E::glossaryTerm::Customers.Churn>': [first, second] });
  });
});
