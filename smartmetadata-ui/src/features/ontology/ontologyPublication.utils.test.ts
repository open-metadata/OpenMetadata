/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import {
  isPublicationTriggerDisabled,
  publicationPendingCountText,
  shouldShowPublicationTrigger,
  versionChipLabel,
} from './ontologyPublication';

const t = (key: string, values?: Record<string, unknown>) => {
  if (key === 'label.ontology-unpublished-count') {
    return `${values?.count} unpublished`;
  }
  if (key === 'label.ontology-release-revision') {
    return `rev ${values?.revision}`;
  }
  const labels: Record<string, string> = {
    'label.unavailable': 'Unavailable',
    'label.loading': 'Loading',
    'label.draft': 'Draft',
    'label.published': 'Published',
    'label.approved': 'Approved',
  };
  return labels[key] ?? key;
};

describe('ontologyPublication utils', () => {
  it('prints official unpublished counts for all-ontologies and a selected owner', () => {
    expect(
      publicationPendingCountText(
        {
          isAllOntologies: true,
          isOntologyError: false,
          isOntologyLoading: false,
          unpublishedCount: { status: 'ready', count: 4 },
        },
        t,
      ),
    ).toBe('4');
    expect(
      publicationPendingCountText(
        {
          isAllOntologies: false,
          isOntologyError: false,
          isOntologyLoading: false,
          unpublishedCount: { status: 'loading' },
          publicationStatus: { unpublishedChanges: 1 },
        },
        t,
      ),
    ).toBe('1');
    expect(
      publicationPendingCountText(
        {
          isAllOntologies: false,
          isOntologyError: false,
          isOntologyLoading: false,
          unpublishedCount: { status: 'loading' },
        },
        t,
      ),
    ).toBe('Unavailable');
    expect(
      publicationPendingCountText(
        {
          isAllOntologies: true,
          isOntologyError: true,
          isOntologyLoading: false,
          unpublishedCount: { status: 'ready', count: 4 },
        },
        t,
      ),
    ).toBe('Unavailable');
  });

  it('hides the official trigger in glossary scope, an empty catalog, or the first list load', () => {
    expect(
      shouldShowPublicationTrigger({
        hasSelectedOntology: false,
        isAllOntologies: true,
        isCatalogEmpty: false,
        isFirstListLoading: false,
      }),
    ).toBe(true);
    expect(
      shouldShowPublicationTrigger({
        hasSelectedOntology: false,
        isAllOntologies: false,
        isCatalogEmpty: false,
        isFirstListLoading: false,
      }),
    ).toBe(false);
    expect(
      shouldShowPublicationTrigger({
        hasSelectedOntology: true,
        isAllOntologies: false,
        isCatalogEmpty: true,
        isFirstListLoading: false,
      }),
    ).toBe(false);
    expect(isPublicationTriggerDisabled(true, true)).toBe(true);
    expect(isPublicationTriggerDisabled(false, true)).toBe(false);
  });

  it('labels the official version chip from the active publication status', () => {
    expect(versionChipLabel(undefined, t)).toBe('Unavailable');
    expect(versionChipLabel({ unpublishedChanges: 0 }, t)).toBe('Draft');
    expect(
      versionChipLabel(
        {
          unpublishedChanges: 1,
          latest: { semanticVersion: '1.5.0', stage: 'Approved' },
          active: { semanticVersion: '1.0.0', releaseRevision: 1 },
        },
        t,
      ),
    ).toBe('v1.0.0 · Approved · 1 unpublished');
  });
});
