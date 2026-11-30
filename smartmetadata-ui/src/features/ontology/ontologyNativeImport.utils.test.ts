/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/client';
import {
  getOwnersOrCurrentUser,
  hasImportableChanges,
  landOnImportedOntology,
  nativeImportOntologyRequest,
  ontologyReviewTaskPath,
  resolveNativeLibraryTarget,
} from '@/features/ontology/ontologyNativeImport.utils';

vi.mock('@/api/ontology', () => ({
  createOntology: vi.fn(),
  getOntologyByName: vi.fn(),
}));

import { createOntology, getOntologyByName } from '@/api/ontology';

const summary = (counts: Partial<Record<string, number>>) =>
  ({
    counts: {
      newConcepts: 0,
      updatedConcepts: 0,
      newProperties: 0,
      updatedProperties: 0,
      newRelations: 0,
      newMappings: 0,
      skippedDefinitions: 0,
      ...counts,
    },
  }) as never;

describe('ontologyNativeImport.utils', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('getOwnersOrCurrentUser returns the current user when owners are empty', () => {
    expect(getOwnersOrCurrentUser([], 'user-1')).toEqual([{ id: 'user-1', type: 'user' }]);
    expect(getOwnersOrCurrentUser([{ id: 'owner-1', type: 'user' }], 'user-1')).toEqual([
      { id: 'owner-1', type: 'user' },
    ]);
    expect(getOwnersOrCurrentUser([], undefined)).toEqual([]);
  });

  it('nativeImportOntologyRequest stamps a UUID name and IRI and current-user owners', () => {
    vi.spyOn(crypto, 'randomUUID').mockReturnValue('11111111-1111-4111-8111-111111111111');
    const request = nativeImportOntologyRequest('Clinical Terms', 'clinical.ttl', 'user-1');
    expect(request).toEqual({
      name: 'clinical-terms-11111111-1111-4111-8111-111111111111',
      displayName: 'Clinical Terms',
      iri: 'urn:openmetadata:ontology:11111111-1111-4111-8111-111111111111',
      namespace: 'urn:openmetadata:ontology:11111111-1111-4111-8111-111111111111:',
      owners: [{ id: 'user-1', type: 'user' }],
    });
  });

  it('landOnImportedOntology sets ontology and drops concept, scope, and draft', () => {
    const current = new URLSearchParams('ontology=old&concept=c1&scope=s&draft=d&view=graph');
    const next = landOnImportedOntology(current, 'ont-2');
    expect(next.get('ontology')).toBe('ont-2');
    expect(next.get('view')).toBe('graph');
    expect(next.has('concept')).toBe(false);
    expect(next.has('scope')).toBe(false);
    expect(next.has('draft')).toBe(false);
  });

  it('ontologyReviewTaskPath uses the official /tasks/:id path', () => {
    expect(ontologyReviewTaskPath({ id: 'task-9' })).toBe('/tasks/task-9');
  });

  it('hasImportableChanges is true only when the official counts include a write', () => {
    expect(hasImportableChanges(summary({}))).toBe(false);
    expect(hasImportableChanges(summary({ newConcepts: 1 }))).toBe(true);
    expect(hasImportableChanges(summary({ skippedDefinitions: 4 }))).toBe(false);
  });

  it('resolveNativeLibraryTarget recovers by name on retry without creating again', async () => {
    const request = nativeImportOntologyRequest('A', 'a.ttl', 'user-1');
    const found = { id: 'ont-1', name: request.name, iri: request.iri, owners: [], reviewers: [] };
    vi.mocked(getOntologyByName).mockResolvedValue(found as never);
    const recovered = await resolveNativeLibraryTarget(request, true);
    expect(recovered).toEqual(found);
    expect(createOntology).not.toHaveBeenCalled();
  });

  it('resolveNativeLibraryTarget recovers by name after a lost create', async () => {
    const request = nativeImportOntologyRequest('A', 'a.ttl', 'user-1');
    const found = { id: 'ont-1', name: request.name, iri: request.iri, owners: [], reviewers: [] };
    vi.mocked(getOntologyByName).mockResolvedValue(found as never);
    vi.mocked(createOntology).mockImplementation(() => Promise.reject(new Error('network')));
    const afterCreate = await resolveNativeLibraryTarget(request, false);
    expect(createOntology).toHaveBeenCalledWith(request);
    expect(afterCreate).toEqual(found);
  });
});
