/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import type { EntityRef } from '@/types/api';
import type { EntityReferenceOption } from './useUserTeamOptions';

export interface ReviewerOptionModel {
  reviewers: EntityRef[];
  excludedIds: string[];
  excludedNames: string[];
}

/**
 * Official OntologyReleaseReviewers availableReviewerOptions: once a team is a
 * reviewer, the picker is empty; a team may be added only when the list is
 * empty; already-selected ids and the official excluded user id/name set are
 * omitted.
 */
export const availableReviewerOptions = (
  options: EntityReferenceOption[],
  model: ReviewerOptionModel,
): EntityReferenceOption[] => {
  if (model.reviewers.some((entry) => entry.type === 'team')) {
    return [];
  }

  return options.filter(({ value }) => {
    if (model.reviewers.some((entry) => entry.id === value.id)) {
      return false;
    }
    if (value.type === 'team') {
      return model.reviewers.length === 0;
    }

    return (
      value.type === 'user' &&
      !model.excludedIds.includes(value.id ?? '') &&
      !model.excludedNames.includes(value.name ?? '')
    );
  });
};

export const reviewerHasTeam = (reviewers: EntityRef[]): boolean =>
  reviewers.some((entry) => entry.type === 'team');
