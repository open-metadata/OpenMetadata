/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official publication / release-export types from openmetadata-ui generated
 * models (ontologyPublicationStatus, ontologyReleaseValidation,
 * ontologyReleaseExportOptions, native import preview, and related enums).
 * Fields are official-has only.
 */
import type { EntityRef } from './api';

/** Official generated/type/ontologyPublicationStatus.ts Stage. */
export type PublicationStage =
  | 'Draft'
  | 'InReview'
  | 'ChangesRequested'
  | 'Approved'
  | 'Published';

export const PublicationStage = {
  Draft: 'Draft',
  InReview: 'InReview',
  ChangesRequested: 'ChangesRequested',
  Approved: 'Approved',
  Published: 'Published',
} as const;

/** Official generated/entity/data/ontology.ts OntologyApprovalRule. */
export type OntologyApprovalRule = 'AllReviewers' | 'AnyReviewer';

export const OntologyApprovalRule = {
  AllReviewers: 'AllReviewers',
  AnyReviewer: 'AnyReviewer',
} as const;

/** Official generated/api/data/captureOntologyRelease.ts VersionBump. */
export type VersionBump = 'major' | 'minor' | 'patch';

export const VersionBump = {
  Major: 'major',
  Minor: 'minor',
  Patch: 'patch',
} as const;

/** Official generated/entity/data/ontologyRelease.ts EntityStatus. */
export type OntologyEntityStatus =
  | 'Approved'
  | 'Archived'
  | 'Deprecated'
  | 'Draft'
  | 'In Review'
  | 'Rejected'
  | 'Unprocessed';

export const OntologyEntityStatus = {
  Approved: 'Approved',
  Archived: 'Archived',
  Deprecated: 'Deprecated',
  Draft: 'Draft',
  InReview: 'In Review',
  Rejected: 'Rejected',
  Unprocessed: 'Unprocessed',
} as const;

/** Official generated/api/data/ontologyReleaseReview.ts ReviewVoteDecision. */
export type ReviewVoteDecision = 'Approved' | 'Rejected';

export const ReviewVoteDecision = {
  Approved: 'Approved',
  Rejected: 'Rejected',
} as const;

/** Official type/ontologyPublicationStatus.json ReviewLock. */
export interface ReviewLockRelease {
  releaseId?: string;
  releaseRevision?: number;
  semanticVersion?: string;
}

export interface ReviewLock {
  inReview?: ReviewLockRelease;
}

/** Official generated/api/data/ontologyReleaseExportOptions.ts */
export interface OntologyReleaseExportOptions {
  includeBoundAssets?: boolean;
  includeInverses?: boolean;
  shaclGate?: boolean;
}

/** Official rest/ontologyExport.constants.ts and type/nativeOntologyExportFormat.ts */
export type OntologyReleaseExportFormat =
  | 'csv'
  | 'jsonld'
  | 'ntriples'
  | 'rdfxml'
  | 'skos'
  | 'skos-xl'
  | 'turtle';

export type OntologyExportFormat = 'turtle' | 'rdfxml' | 'ntriples' | 'jsonld';

export interface OntologyReleaseChangeSummary {
  added: number;
  changed: number;
  deprecated?: number;
  removed: number;
}

export interface ShaclFinding {
  focusIri?: string;
  message?: string;
  severity?: 'VIOLATION' | 'WARNING';
  shapeIri?: string;
}

export interface OntologyShaclReport {
  findings: ShaclFinding[];
  truncated?: boolean;
  violationCount?: number;
  warningCount?: number;
}

export interface OntologyStructureViolation {
  memberId?: string;
  memberKind?: string;
  releaseId?: string;
  violation?: {
    code?: string;
    message?: string;
    path?: string;
    severity?: string;
  };
}

export interface OntologyReleaseStructureReport {
  contentDigest?: string;
  releaseId?: string;
  valid?: boolean;
  violationCount?: number;
  violations: OntologyStructureViolation[];
}

export interface OntologyDeprecationImpact {
  boundAssetCount?: number;
  boundAssets: EntityRef[];
  definition?: EntityRef;
  domainProperties: EntityRef[];
  rangeProperties: EntityRef[];
  subclasses: EntityRef[];
}

/**
 * Official generated/api/data/ontologyReleaseValidation.ts.
 * Replaces the earlier shallow valid/errors/warnings sketch.
 */
export interface OntologyReleaseValidation {
  baseReleaseId?: string;
  contentDigest?: string;
  deprecationImpacts: OntologyDeprecationImpact[];
  logicalCheck?: string;
  releaseId?: string;
  shacl?: OntologyShaclReport;
  structure?: OntologyReleaseStructureReport;
  valid?: boolean;
}

export type NativeOntologyImportFormat = 'csv' | 'jsonld' | 'ntriples' | 'rdfxml' | 'turtle';

export interface NativeOntologyImportCounts {
  newConcepts: number;
  newMappings: number;
  newProperties: number;
  newRelations: number;
  skippedDefinitions: number;
  skippedRelations: number;
  updatedConcepts: number;
  updatedProperties: number;
}

export interface NativeOntologyImportSummary {
  counts: NativeOntologyImportCounts;
  detectedFormat?: NativeOntologyImportFormat;
  ontologyLabel?: string;
}

export interface NativeOntologyImportDetection {
  detectedFormat?: NativeOntologyImportFormat;
}

export interface PreviewNativeOntologyImportRequest {
  data: string;
  fileName?: string;
  format?: NativeOntologyImportFormat;
}

export interface OntologyReleaseEvent {
  activationRevision?: number;
  contentDigest?: string;
  createdAt?: number;
  createdBy?: string;
  eventType?: string;
  id?: string;
  ontologyId?: string;
  previousReleaseId?: string;
  releaseId?: string;
  taskId?: string;
}

export interface OntologyWorkingDiff {
  state: {
    ontologyId?: string;
    workingRevision?: number;
    lastReleaseRevision?: number;
    activeReleaseId?: string;
    activationRevision?: number;
  };
  changes?: unknown[];
  groups?: unknown[];
  paging?: { after?: string };
}

export type OntologyReviewAssigneeStatus = 'Approved' | 'Pending' | 'Rejected';

/** Official generated/api/data/ontologyReleaseReview.ts TaskReviewVote. */
export interface OntologyReleaseReviewVote {
  assignee: EntityRef;
  comment?: string;
  decision: ReviewVoteDecision;
  stage?: string;
  timestamp: number;
  voter: EntityRef;
}

/** Official generated/api/data/ontologyReleaseReview.ts Assignee. */
export interface OntologyReleaseReviewAssignee {
  assignee: EntityRef;
  status: OntologyReviewAssigneeStatus;
  vote?: OntologyReleaseReviewVote;
}

/** Official generated/api/data/ontologyReleaseReview.ts Decision. */
export interface OntologyReleaseReviewDecision {
  decision: ReviewVoteDecision;
  reason?: string;
  timestamp: number;
  user: EntityRef;
}

/** Official generated/api/data/ontologyReleaseReview.ts OntologyReleaseReview. */
export interface OntologyReleaseReview {
  approvalRule: OntologyApprovalRule;
  assignees: OntologyReleaseReviewAssignee[];
  callerCanVote: boolean;
  callerCompletesRule: boolean;
  latestDecision?: OntologyReleaseReviewDecision;
  ontology: EntityRef;
  release: EntityRef;
  requester?: EntityRef;
  status: OntologyEntityStatus;
  task: EntityRef;
  taskId?: string;
}

export interface OfficialShaclValidationResult {
  conforms: boolean;
  report: string;
}
