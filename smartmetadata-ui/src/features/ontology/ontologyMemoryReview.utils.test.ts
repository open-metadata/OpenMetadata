/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import type { OntologyChangeSet } from '@/types/ontologyEdit';
import {
  computeChangeSetPermissions,
  isMemoryProposal,
  isReviewable,
  operationName,
  operationTypeLabelKey,
  reviewableDrafts,
  scopeName,
  sourceMemoryIds,
} from './ontologyMemoryReview';

const draft: OntologyChangeSet = {
  description: 'Derived from an inactive customer memory',
  displayName: 'memory-glossary-16',
  fullyQualifiedName: 'memory-glossary-16',
  glossaries: [{ id: 'business-id', name: 'business', type: 'glossary' }],
  id: 'draft-16',
  name: 'memory-glossary-16',
  operations: [
    {
      confidence: 0.85,
      id: 'operation-1',
      operationType: 'CREATE_TERM',
      sourceMemoryIds: ['memory-1'],
      state: 'ACTIVE',
      term: { description: 'A customer inactive for at least three months', name: 'inactive_customer' },
    },
  ],
  state: 'DRAFT',
  undoCursor: 1,
  updatedAt: 10,
};

describe('ontologyMemoryReview utils', () => {
  it('computes official change-set review permissions', () => {
    expect(computeChangeSetPermissions(true, {}, {})).toEqual({
      canApply: true,
      canDiscard: true,
      canSubmit: true,
    });
    expect(
      computeChangeSetPermissions(false, { EditAll: true }, {}),
    ).toEqual({ canApply: true, canDiscard: false, canSubmit: true });
    expect(
      computeChangeSetPermissions(false, { EditGlossaryTerms: true }, { EditAll: true }),
    ).toEqual({ canApply: false, canDiscard: true, canSubmit: true });
    expect(computeChangeSetPermissions(false, {}, {})).toEqual({
      canApply: false,
      canDiscard: false,
      canSubmit: false,
    });
  });

  it('keeps only unique memory-sourced reviewable drafts, newest first', () => {
    const applied: OntologyChangeSet = { ...draft, id: 'applied', state: 'APPLIED', updatedAt: 30 };
    const older: OntologyChangeSet = { ...draft, id: 'draft-15', updatedAt: 5 };
    const unsourced: OntologyChangeSet = {
      ...draft,
      id: 'plain',
      operations: [{ ...draft.operations[0], sourceMemoryIds: [] }],
      updatedAt: 40,
    };
    const result = reviewableDrafts([draft, older, draft, applied, unsourced]);
    expect(result.map((item) => item.id)).toEqual(['draft-16', 'draft-15']);
    expect(isMemoryProposal(unsourced)).toBe(false);
    expect(isReviewable(applied)).toBe(false);
  });

  it('labels operations and scopes the way official review does', () => {
    expect(operationName(draft.operations[0])).toBe('inactive_customer');
    expect(operationTypeLabelKey(draft.operations[0])).toEqual({
      key: 'label.new-entity',
      entityKey: 'label.glossary-term',
    });
    expect(scopeName(draft)).toBe('business');
    expect(sourceMemoryIds(draft)).toEqual(['memory-1']);
    expect(
      operationTypeLabelKey({
        id: 'op-2',
        operationType: 'UPSERT_CONCEPT',
        state: 'ACTIVE',
        targetId: 'customer',
        concept: { id: 'customer', name: 'Customer' },
      }),
    ).toEqual({ key: 'label.edit-entity', entityKey: 'label.concept' });
  });
});
