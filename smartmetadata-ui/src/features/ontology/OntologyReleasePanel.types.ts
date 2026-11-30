/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { OntologyReleaseReview } from '@/types/ontologyEdit';
import type { OntologyRelease } from '@/types/ontology';
import type { ReviewLock, PublicationStage } from '@/types/ontologyPublication';
import type { PublicationRead, ReviewSettings } from './useOntologyPublication.types';

export type ReleaseTaskLink = { id: string; label: string; href: string };
export type ReleaseStage =
  | { stage: 'Draft'; candidate: OntologyRelease | null }
  | { stage: 'InReview'; candidate: OntologyRelease; task: ReleaseTaskLink }
  | {
      stage: 'ChangesRequested';
      candidate: OntologyRelease;
      task: ReleaseTaskLink;
      rejection: { actor: string; reason: string };
    }
  | { stage: 'Approved'; candidate: OntologyRelease; task?: ReleaseTaskLink }
  | { stage: 'Published'; candidate: OntologyRelease; task?: ReleaseTaskLink };
export type ReleasePanelView = PublicationRead<
  ReleaseStage & {
    settings: ReviewSettings;
    lock: PublicationRead<ReviewLock>;
    excludedIds: string[];
    excludedNames: string[];
    assignees: OntologyReleaseReview['assignees'];
    canEditSettings: boolean;
    canRequestReview: boolean;
    unpublishedChanges: number;
  }
>;
export type { PublicationStage };
