/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import {
  getOntologyChangeSet,
  listOntologyChangeSets,
} from '@/api/ontologyEdit';
import type {
  OntologyChangeOperation,
  OntologyChangeSet,
  OntologyChangeSetState,
} from '@/types/ontologyEdit';

export const CHANGE_SET_FIELDS = 'operations';
export const PAGE_SIZE = 50;
export const REVIEWABLE_STATES: OntologyChangeSetState[] = [
  'DRAFT',
  'SUBMITTED',
  'APPLY_FAILED',
];

const STATE_LABEL_KEYS: Partial<Record<OntologyChangeSetState, string>> = {
  DRAFT: 'label.draft',
  SUBMITTED: 'label.in-review',
  APPLY_FAILED: 'label.failed',
};

const DEFINITION_LABELS: Partial<Record<OntologyChangeOperation['operationType'], string>> = {
  UPSERT_CONCEPT: 'label.concept',
  DELETE_CONCEPT: 'label.concept',
  UPSERT_PROPERTY: 'label.property',
  DELETE_PROPERTY: 'label.property',
  UPSERT_AXIOM: 'label.constraint',
  DELETE_AXIOM: 'label.constraint',
};

export type MemoryReviewPermissions = {
  canApply: boolean;
  canDiscard: boolean;
  canSubmit: boolean;
};

export function computeChangeSetPermissions(
  isAdminUser: boolean | undefined,
  glossaryOps: Record<string, boolean> | null | undefined,
  changeSetOps: Record<string, boolean> | null | undefined,
): MemoryReviewPermissions {
  const canApply = Boolean(isAdminUser) || glossaryOps?.EditAll === true;
  const canSubmit = canApply || glossaryOps?.EditGlossaryTerms === true;
  const canDiscard = Boolean(isAdminUser) || changeSetOps?.EditAll === true;
  return { canApply, canDiscard, canSubmit };
}

export function getEntityName(
  entity?: { displayName?: unknown; name?: unknown } | Record<string, unknown> | null,
): string {
  if (!entity) {
    return '';
  }
  const displayName = (entity as { displayName?: unknown }).displayName;
  const name = (entity as { name?: unknown }).name;
  if (typeof displayName === 'string' && displayName) {
    return displayName;
  }
  if (typeof name === 'string' && name) {
    return name;
  }
  return '';
}

export function stateLabelKey(state: OntologyChangeSetState | undefined): string | undefined {
  return state ? STATE_LABEL_KEYS[state] : undefined;
}

export function operationTypeLabelKey(operation: OntologyChangeOperation): {
  key: string;
  entityKey?: string;
  rawType?: string;
} {
  const type = operation.operationType;
  const definitionLabel = DEFINITION_LABELS[type];
  if (definitionLabel) {
    const upsertAction = operation.targetId ? 'label.edit-entity' : 'label.new-entity';
    return {
      key: type.startsWith('DELETE_') ? 'label.delete-entity' : upsertAction,
      entityKey: definitionLabel,
    };
  }
  if (type === 'CREATE_GLOSSARY') {
    return { key: 'label.new-entity', entityKey: 'label.glossary' };
  }
  if (type === 'CREATE_TERM') {
    return { key: 'label.new-entity', entityKey: 'label.glossary-term' };
  }
  return { key: '', rawType: type };
}

export function isMemoryProposal(changeSet: OntologyChangeSet): boolean {
  return changeSet.operations.some((operation) => (operation.sourceMemoryIds?.length ?? 0) > 0);
}

export function isReviewable(changeSet: OntologyChangeSet): boolean {
  return Boolean(changeSet.state && REVIEWABLE_STATES.includes(changeSet.state));
}

export function sourceMemoryIds(changeSet: OntologyChangeSet): string[] {
  return [
    ...new Set(changeSet.operations.flatMap((operation) => operation.sourceMemoryIds ?? [])),
  ];
}

export function nativeDefinition(
  operation: OntologyChangeOperation,
): Record<string, unknown> | undefined {
  return operation.concept ?? operation.property ?? operation.axiom;
}

export function scopeName(changeSet: OntologyChangeSet): string {
  const scope = changeSet.ontology
    ? [changeSet.ontology]
    : changeSet.glossaries ?? [];
  return scope.map((item) => getEntityName(item)).join(', ');
}

export function operationName(operation: OntologyChangeOperation): string {
  const definition = nativeDefinition(operation);
  if (definition) {
    return getEntityName(definition);
  }
  if (operation.operationType === 'CREATE_GLOSSARY') {
    return getEntityName(operation.glossary);
  }
  return getEntityName(operation.term) || operation.targetId || '';
}

export function changeSetName(changeSet: OntologyChangeSet): string {
  return changeSet.displayName || changeSet.name;
}

export function selectedDraft(
  changeSets: OntologyChangeSet[],
  selectedId?: string,
): OntologyChangeSet | undefined {
  return changeSets.find((changeSet) => changeSet.id === selectedId) ?? changeSets[0];
}

export function reviewableDrafts(drafts: OntologyChangeSet[]): OntologyChangeSet[] {
  return drafts
    .filter(
      (changeSet, index, all) =>
        isMemoryProposal(changeSet)
        && isReviewable(changeSet)
        && all.findIndex((candidate) => candidate.id === changeSet.id) === index,
    )
    .sort((a, b) => (b.updatedAt ?? 0) - (a.updatedAt ?? 0));
}

export function applyErrorMessage(changeSet: OntologyChangeSet): string {
  return (changeSet.applicationResult?.results ?? [])
    .map((result) => result.message)
    .filter((message): message is string => Boolean(message))
    .join('; ');
}

export async function loadMemoryDrafts(
  initialDraftId?: string,
  after?: string,
  ontologyId?: string,
): Promise<{ drafts: OntologyChangeSet[]; after?: string }> {
  const [linked, page] = await Promise.all([
    initialDraftId && !after
      ? getOntologyChangeSet(initialDraftId, CHANGE_SET_FIELDS).catch(() => undefined)
      : Promise.resolve(undefined),
    listOntologyChangeSets({
      ...(after ? { after } : {}),
      fields: CHANGE_SET_FIELDS,
      limit: PAGE_SIZE,
      memorySourced: true,
      state: REVIEWABLE_STATES,
    }),
  ]);

  return {
    after: page.paging?.after,
    drafts: reviewableDrafts([
      ...(linked ? [linked] : []),
      ...page.data,
    ]).filter((draft) => !ontologyId || draft.ontology?.id === ontologyId),
  };
}
