/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { ApiError } from '@/api/client';
import { createOntology, getOntologyByName } from '@/api/ontology';
import type { CreateOntologyRequest, Ontology } from '@/types/ontology';
import type { CreateOntologyChangeSetRequest } from '@/types/ontologyEdit';
import type { NativeOntologyImportSummary } from '@/types/ontologyPublication';

export const NATIVE_IMPORT_MAX_BYTES = 10 * 1024 * 1024;
const DRAFT_SEARCH_PARAM = 'draft';
const NAME_STEM_LIMIT = 40;

export function getOwnersOrCurrentUser(
  owners: { id: string; type: string }[],
  currentUserId?: string,
): { id: string; type: string }[] {
  if (owners.length > 0 || !currentUserId) {
    return owners;
  }
  return [{ id: currentUserId, type: 'user' }];
}

const fileStem = (fileName: string) => {
  const dot = fileName.lastIndexOf('.');
  return dot > 0 ? fileName.slice(0, dot) : fileName;
};

const slugOf = (text: string) =>
  text
    .toLowerCase()
    .replaceAll(/[^a-z0-9]+/g, '-')
    .replaceAll(/^-+|-+$/g, '')
    .slice(0, NAME_STEM_LIMIT)
    .replaceAll(/-+$/g, '');

/**
 * Official nativeImportOntologyRequest: the name carries a fresh UUID so a
 * retry after a lost response finds this ontology by name and IRI instead of
 * creating a second one.
 */
export const nativeImportOntologyRequest = (
  label: string | undefined,
  fileName: string,
  userId: string,
): CreateOntologyRequest => {
  const id = crypto.randomUUID();
  const title = label?.trim() || fileStem(fileName);
  return {
    name: `${slugOf(title) || 'ontology'}-${id}`,
    displayName: title,
    iri: `urn:openmetadata:ontology:${id}`,
    namespace: `urn:openmetadata:ontology:${id}:`,
    owners: getOwnersOrCurrentUser([], userId),
  };
};

/** Official landOnImportedOntology: the page loads the target from `?ontology=`. */
export const landOnImportedOntology = (current: URLSearchParams, ontologyId: string) => {
  const next = new URLSearchParams(current);
  next.set('ontology', ontologyId);
  next.delete('concept');
  next.delete('scope');
  next.delete(DRAFT_SEARCH_PARAM);
  return next;
};

const recoverTarget = async (request: CreateOntologyRequest) => {
  try {
    const found = await getOntologyByName(request.name);
    if (found.name !== request.name || found.iri !== request.iri || found.deleted) {
      throw new Error('The retained ontology identity does not match.');
    }
    return found;
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      return undefined;
    }
    throw error;
  }
};

/** Official resolveNativeLibraryTarget: create, or recover after a lost response. */
export const resolveNativeLibraryTarget = async (
  request: CreateOntologyRequest,
  retry: boolean,
) => {
  if (retry) {
    const found = await recoverTarget(request);
    if (found) {
      return found;
    }
  }
  try {
    return await createOntology(request);
  } catch (error) {
    const found = await recoverTarget(request);
    if (found) {
      return found;
    }
    throw error;
  }
};

export const hasImportableChanges = (summary: NativeOntologyImportSummary) => {
  const { counts } = summary;
  return (
    counts.newConcepts +
      counts.updatedConcepts +
      counts.newProperties +
      counts.updatedProperties +
      counts.newRelations >
    0
  );
};

export const ontologyReviewTaskPath = (task: { id: string }) => `/tasks/${task.id}`;

export type NativeInstallTarget =
  | { kind: 'existing'; ontology: Ontology }
  | { kind: 'new'; request: CreateOntologyRequest };

export type NativeInstallOutcome = 'applied' | 'unchanged';

export function isChangeSetPlan(
  value: CreateOntologyChangeSetRequest | undefined,
): value is CreateOntologyChangeSetRequest {
  return Boolean(value);
}
