/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { describe, expect, it } from 'vitest';
import type { EntityRef } from '@/types/api';
import { availableReviewerOptions } from './OntologyReleaseReviewers.utils';
import type { EntityReferenceOption } from './useUserTeamOptions';

const option = (id: string, type: 'user' | 'team', name = id): EntityReferenceOption => ({
  id,
  label: name,
  supportingText: name,
  value: { id, name, type },
});

describe('availableReviewerOptions', () => {
  const catalog = [
    option('alice', 'user'),
    option('bob', 'user'),
    option('platform', 'team'),
  ];

  it('omits already selected reviewers and excluded users', () => {
    const reviewers: EntityRef[] = [{ id: 'alice', name: 'alice', type: 'user' }];
    const labels = availableReviewerOptions(catalog, {
      reviewers,
      excludedIds: ['bob'],
      excludedNames: [],
    }).map((entry) => entry.id);
    expect(labels).toEqual([]);
  });

  it('offers a team only when no reviewers are configured', () => {
    expect(
      availableReviewerOptions(catalog, {
        reviewers: [],
        excludedIds: [],
        excludedNames: [],
      }).map((entry) => entry.id),
    ).toEqual(['alice', 'bob', 'platform']);

    expect(
      availableReviewerOptions(catalog, {
        reviewers: [{ id: 'alice', name: 'alice', type: 'user' }],
        excludedIds: [],
        excludedNames: [],
      }).map((entry) => entry.id),
    ).toEqual(['bob']);
  });

  it('returns no options once a team is already a reviewer', () => {
    expect(
      availableReviewerOptions(catalog, {
        reviewers: [{ id: 'platform', name: 'platform', type: 'team' }],
        excludedIds: [],
        excludedNames: [],
      }),
    ).toEqual([]);
  });

  it('excludes users by official excluded name', () => {
    expect(
      availableReviewerOptions(catalog, {
        reviewers: [],
        excludedIds: [],
        excludedNames: ['bob'],
      }).map((entry) => entry.id),
    ).toEqual(['alice', 'platform']);
  });
});
