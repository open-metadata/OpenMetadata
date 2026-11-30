/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { Ontology, OntologyPublicationStatus } from '@/types/ontology';

export type PublicationTab = 'changes' | 'releases';

export type UnpublishedCount =
  | { status: 'ready'; count: number }
  | { status: 'loading' | 'unavailable' };

export const PUBLICATION_STATUS_FIELDS = 'publicationStatus';

export const COUNT_WORKERS = 4;

export function publicationPendingCountText(
  options: {
    isAllOntologies: boolean;
    isOntologyError: boolean;
    isOntologyLoading: boolean;
    unpublishedCount: UnpublishedCount;
    publicationStatus?: OntologyPublicationStatus;
  },
  t: (key: string) => string,
): string {
  if (options.isOntologyError) {
    return t('label.unavailable');
  }
  if (options.isAllOntologies) {
    if (options.unpublishedCount.status === 'unavailable') {
      return t('label.unavailable');
    }
    return options.unpublishedCount.status === 'ready'
      ? String(options.unpublishedCount.count)
      : t('label.loading');
  }
  if (options.isOntologyLoading) {
    return t('label.loading');
  }
  return options.publicationStatus?.unpublishedChanges === undefined
    ? t('label.unavailable')
    : String(options.publicationStatus.unpublishedChanges);
}

export function shouldShowPublicationTrigger(options: {
  hasSelectedOntology: boolean;
  isAllOntologies: boolean;
  isCatalogEmpty: boolean;
  isFirstListLoading: boolean;
}): boolean {
  if ((!options.hasSelectedOntology && !options.isAllOntologies) || options.isCatalogEmpty || options.isFirstListLoading) {
    return false;
  }
  return true;
}

export function isPublicationTriggerDisabled(isAllOntologies: boolean, isOntologyError: boolean): boolean {
  return isAllOntologies && isOntologyError;
}

export function versionChipLabel(
  status: OntologyPublicationStatus | undefined,
  t: (key: string, values?: Record<string, unknown>) => string,
): string {
  const active = status?.active;
  let version = t(status ? 'label.draft' : 'label.unavailable');
  if (active) {
    version = active.semanticVersion
      ? `v${active.semanticVersion}`
      : t('label.ontology-release-revision', { revision: active.releaseRevision });
  }
  const parts = [version];
  const stage = status?.latest?.stage;
  if ((status?.unpublishedChanges ?? 0) > 0 || (stage && stage !== 'PUBLISHED' && stage !== 'Published')) {
    if (stage && stage !== 'PUBLISHED' && stage !== 'Published') {
      const key = stageLabelKey(stage);
      parts.push(key ? t(key) : stage);
    } else if ((status?.unpublishedChanges ?? 0) > 0 && !stage) {
      parts.push(t('label.draft'));
    }
  }
  if ((status?.unpublishedChanges ?? 0) > 0) {
    parts.push(t('label.ontology-unpublished-count', { count: status?.unpublishedChanges }));
  }
  return parts.join(' · ');
}

export function stageLabelKey(stage?: string): string | undefined {
  if (!stage) {
    return undefined;
  }
  const normalized = stage.toLowerCase();
  if (normalized === 'published') {
    return 'label.published';
  }
  if (normalized === 'approved') {
    return 'label.approved';
  }
  if (normalized === 'draft') {
    return 'label.draft';
  }
  if (normalized === 'in_review' || normalized === 'in-review' || normalized === 'review') {
    return 'label.in-review';
  }
  return undefined;
}

export function publicationIdentity(userId: string | undefined, scopeKey: string): string {
  return JSON.stringify([userId, scopeKey]);
}

export function getEntityName(entity?: { displayName?: string; name?: string } | null): string {
  if (!entity) {
    return '';
  }
  return entity.displayName || entity.name || '';
}

export function unpublishedCandidates(ontologies: Ontology[]): Ontology[] {
  return ontologies.filter(
    (owner) => !owner.deleted && owner.publicationStatus?.unpublishedChanges !== 0,
  );
}
