/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { Ontology, OntologyRelease } from '@/types/ontology';
import type { OntologyReleaseReview, OntologyState } from '@/types/ontologyEdit';
import type { VersionBump } from '@/types/ontologyPublication';

type CaptureOntologyRelease = { versionBump?: VersionBump; releaseNotes?: string };

export type PublicationRead<T> =
  | { kind: 'loading' }
  | { kind: 'unavailable'; reason: 'failed' | 'stale' | 'missing' }
  | { kind: 'ready'; value: T };

export type ReviewSettings = Required<
  Pick<Ontology, 'reviewers' | 'approvalRule'>
>;
export type OntologyReleaseMetadata = Pick<
  CaptureOntologyRelease,
  'versionBump' | 'releaseNotes'
>;
export type CurrentPublication = {
  ontology: Ontology;
  state: OntologyState;
  candidate: OntologyRelease | null;
  review: OntologyReleaseReview | null;
};
export type ReceiptScope = {
  origin: string;
  userId: string;
  ontologyId: string;
};
export type CapturedIdentity = Pick<
  OntologyRelease,
  | 'id'
  | 'releaseRevision'
  | 'semanticVersion'
  | 'contentDigest'
  | 'sourceWorkingRevision'
  | 'fullyQualifiedName'
  | 'baseReleaseId'
  | 'releaseNotes'
>;
export type PublicationReceipt = ReceiptScope & { state: OntologyState } & (
    | {
        operation: 'capture';
        phase: 'running' | 'unknown';
        intent: 'capture' | 'review';
        metadata: OntologyReleaseMetadata;
        expectedVersion?: string;
      }
    | {
        operation: 'review';
        phase: 'running' | 'unknown' | 'failed';
        release: CapturedIdentity;
      }
    | {
        operation: 'activation';
        phase: 'running' | 'unknown' | 'conflict';
        release: CapturedIdentity;
      }
  );
export type ReceiptRead = PublicationRead<PublicationReceipt | null>;
export type SettingsOutcome = { kind: 'saved' | 'conflict' | 'unavailable' };
