/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { asBoolean, asNumber, asRecord, asString, mapEntityRefs, parsePaged } from '@/api/json';
import { ApiError, apiRequest } from '@/api/client';
import type { Paged } from '@/types/admin';
import type { OntologyRelease } from '@/types/ontology';
import type { OntologyState } from '@/types/ontologyEdit';
import type {
  NativeOntologyImportDetection,
  NativeOntologyImportSummary,
  OntologyDeprecationImpact,
  OntologyReleaseChangeSummary,
  OntologyReleaseEvent,
  OntologyReleaseExportFormat,
  OntologyReleaseExportOptions,
  OntologyReleaseStructureReport,
  OntologyReleaseValidation,
  OntologyShaclReport,
  OntologyStructureViolation,
  OntologyWorkingDiff,
  PreviewNativeOntologyImportRequest,
} from '@/types/ontologyPublication';
const TURTLE_MEDIA_TYPE = 'text/turtle';

/** Official rest/ontologyExport.constants.ts NATIVE_EXPORT_MEDIA_TYPES. */
const NATIVE_EXPORT_MEDIA_TYPES: Record<string, string> = {
  csv: 'text/csv',
  jsonld: 'application/ld+json',
  ntriples: 'application/n-triples',
  rdfxml: 'application/rdf+xml',
  skos: TURTLE_MEDIA_TYPE,
  'skos-xl': TURTLE_MEDIA_TYPE,
  turtle: TURTLE_MEDIA_TYPE,
};

const ONTOLOGIES_PATH = '/v1/ontologies';
const RELEASES_PATH = '/v1/ontologyReleases';

export function mapOntologyState(raw: Record<string, unknown>): OntologyState {
  return {
    ontologyId: asString(raw.ontologyId) || undefined,
    workingRevision: asNumber(raw.workingRevision),
    lastReleaseRevision: asNumber(raw.lastReleaseRevision),
    activeReleaseId: asString(raw.activeReleaseId) || undefined,
    activationRevision: asNumber(raw.activationRevision),
  };
}

function mapChangeSummary(raw: unknown): OntologyReleaseChangeSummary | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  return {
    added: asNumber(rec.added) ?? 0,
    changed: asNumber(rec.changed) ?? 0,
    deprecated: asNumber(rec.deprecated),
    removed: asNumber(rec.removed) ?? 0,
  };
}

/**
 * Official OntologyRelease mapper used by list/get/history/capture.
 * Extends the earlier shallow mapper with official capture-identity and
 * change-summary fields the publication hook and release panel need.
 */
export function mapOntologyRelease(raw: Record<string, unknown>): OntologyRelease | null {
  const id = asString(raw.id);
  const name = asString(raw.name);
  if (!id && !name) {
    return null;
  }
  const ontologyRefs = mapEntityRefs(raw.ontology ? [raw.ontology] : []);
  return {
    id,
    name,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    ontology: ontologyRefs[0],
    semanticVersion: asString(raw.semanticVersion) || undefined,
    releaseNotes: asString(raw.releaseNotes) || undefined,
    sealedAt: asNumber(raw.sealedAt),
    sealedBy: asString(raw.sealedBy) || undefined,
    memberCount: asNumber(raw.memberCount),
    entityStatus: asString(raw.entityStatus) || undefined,
    owners: mapEntityRefs(raw.owners),
    reviewers: mapEntityRefs(raw.reviewers),
    contentDigest: asString(raw.contentDigest) || undefined,
    releaseRevision: asNumber(raw.releaseRevision),
    sourceWorkingRevision: asNumber(raw.sourceWorkingRevision),
    baseReleaseId: asString(raw.baseReleaseId) || undefined,
    changeSummary: mapChangeSummary(raw.changeSummary),
    reviewAuthor: asString(raw.reviewAuthor) || undefined,
    reviewTask: asString(raw.reviewTask) || undefined,
    version: asNumber(raw.version),
  };
}

function mapImpact(raw: unknown): OntologyDeprecationImpact | null {
  const rec = asRecord(raw);
  if (!rec) {
    return null;
  }
  const definitionRefs = mapEntityRefs(rec.definition ? [rec.definition] : []);
  return {
    boundAssetCount: asNumber(rec.boundAssetCount),
    boundAssets: mapEntityRefs(rec.boundAssets),
    definition: definitionRefs[0],
    domainProperties: mapEntityRefs(rec.domainProperties),
    rangeProperties: mapEntityRefs(rec.rangeProperties),
    subclasses: mapEntityRefs(rec.subclasses),
  };
}

function mapShacl(raw: unknown): OntologyShaclReport | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  const findings = Array.isArray(rec.findings)
    ? rec.findings.flatMap((item) => {
        const row = asRecord(item);
        return row
          ? [
              {
                focusIri: asString(row.focusIri) || undefined,
                message: asString(row.message) || undefined,
                severity: (asString(row.severity) as OntologyShaclReport['findings'][number]['severity']) || undefined,
                shapeIri: asString(row.shapeIri) || undefined,
              },
            ]
          : [];
      })
    : [];
  return {
    findings,
    truncated: asBoolean(rec.truncated) ?? undefined,
    violationCount: asNumber(rec.violationCount),
    warningCount: asNumber(rec.warningCount),
  };
}

function mapStructure(raw: unknown): OntologyReleaseStructureReport | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  const violations: OntologyStructureViolation[] = Array.isArray(rec.violations)
    ? rec.violations.flatMap((item) => {
        const row = asRecord(item);
        if (!row) {
          return [];
        }
        const violation = asRecord(row.violation);
        return [
          {
            memberId: asString(row.memberId) || undefined,
            memberKind: asString(row.memberKind) || undefined,
            releaseId: asString(row.releaseId) || undefined,
            violation: violation
              ? {
                  code: asString(violation.code) || undefined,
                  message: asString(violation.message) || undefined,
                  path: asString(violation.path) || undefined,
                  severity: asString(violation.severity) || undefined,
                }
              : undefined,
          },
        ];
      })
    : [];
  return {
    contentDigest: asString(rec.contentDigest) || undefined,
    releaseId: asString(rec.releaseId) || undefined,
    valid: asBoolean(rec.valid) ?? undefined,
    violationCount: asNumber(rec.violationCount),
    violations,
  };
}

export function mapOntologyReleaseValidation(raw: Record<string, unknown>): OntologyReleaseValidation {
  return {
    baseReleaseId: asString(raw.baseReleaseId) || undefined,
    contentDigest: asString(raw.contentDigest) || undefined,
    deprecationImpacts: Array.isArray(raw.deprecationImpacts)
      ? raw.deprecationImpacts.flatMap((item) => {
          const mapped = mapImpact(item);
          return mapped ? [mapped] : [];
        })
      : [],
    logicalCheck: asString(raw.logicalCheck) || undefined,
    releaseId: asString(raw.releaseId) || undefined,
    shacl: mapShacl(raw.shacl),
    structure: mapStructure(raw.structure),
    valid: asBoolean(raw.valid) ?? undefined,
  };
}

function mapEvent(raw: Record<string, unknown>): OntologyReleaseEvent | null {
  const id = asString(raw.id);
  if (!id) {
    return null;
  }
  return {
    id,
    activationRevision: asNumber(raw.activationRevision),
    contentDigest: asString(raw.contentDigest) || undefined,
    createdAt: asNumber(raw.createdAt),
    createdBy: asString(raw.createdBy) || undefined,
    eventType: asString(raw.eventType) || undefined,
    ontologyId: asString(raw.ontologyId) || undefined,
    previousReleaseId: asString(raw.previousReleaseId) || undefined,
    releaseId: asString(raw.releaseId) || undefined,
    taskId: asString(raw.taskId) || undefined,
  };
}

function mapImportCounts(raw: unknown): NativeOntologyImportSummary['counts'] {
  const rec = asRecord(raw) ?? {};
  const n = (key: string) => asNumber(rec[key]) ?? 0;
  return {
    newConcepts: n('newConcepts'),
    newMappings: n('newMappings'),
    newProperties: n('newProperties'),
    newRelations: n('newRelations'),
    skippedDefinitions: n('skippedDefinitions'),
    skippedRelations: n('skippedRelations'),
    updatedConcepts: n('updatedConcepts'),
    updatedProperties: n('updatedProperties'),
  };
}

export function mapNativeImportSummary(raw: Record<string, unknown>): NativeOntologyImportSummary {
  return {
    counts: mapImportCounts(raw.counts),
    detectedFormat: (asString(raw.detectedFormat) as NativeOntologyImportSummary['detectedFormat']) || undefined,
    ontologyLabel: asString(raw.ontologyLabel) || undefined,
  };
}

/** Official listOntologyReleaseHistory: GET /v1/ontologies/{id}/releases. */
export function listOntologyReleaseHistory(
  ontologyId: string,
  params: { limit?: number; after?: string } = {},
  signal?: AbortSignal,
): Promise<Paged<OntologyRelease>> {
  return apiRequest<unknown>(`${ONTOLOGIES_PATH}/${encodeURIComponent(ontologyId)}/releases`, {
    query: { limit: params.limit, after: params.after },
    signal,
  }).then((payload) => parsePaged(payload, mapOntologyRelease));
}

/** Official getOntologyReleaseEvents: GET /v1/ontologyReleases/{id}/events. */
export function getOntologyReleaseEvents(
  releaseId: string,
  params: { limit?: number; after?: string } = {},
  signal?: AbortSignal,
): Promise<Paged<OntologyReleaseEvent>> {
  return apiRequest<unknown>(`${RELEASES_PATH}/${encodeURIComponent(releaseId)}/events`, {
    query: { limit: params.limit, after: params.after },
    signal,
  }).then((payload) => parsePaged(payload, mapEvent));
}

/** Official getOntologyWorkingDiff: GET /v1/ontologies/{id}/working/diff. */
export async function getOntologyWorkingDiff(
  ontologyId: string,
  params: { limit?: number; after?: string; groupBy?: 'concept' } = {},
  signal?: AbortSignal,
): Promise<OntologyWorkingDiff> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGIES_PATH}/${encodeURIComponent(ontologyId)}/working/diff`,
    { query: { limit: params.limit, after: params.after, groupBy: params.groupBy }, signal },
  );
  const root = asRecord(raw) ?? {};
  const stateRaw = asRecord(root.state) ?? {};
  return {
    state: mapOntologyState(stateRaw),
    changes: Array.isArray(root.changes) ? root.changes : undefined,
    groups: Array.isArray(root.groups) ? root.groups : undefined,
    paging: asRecord(root.paging) ? { after: asString((asRecord(root.paging) ?? {}).after) || undefined } : undefined,
  };
}

/** Official getOntologyRelease: GET /v1/ontologyReleases/{id}. */
export async function getOntologyRelease(releaseId: string, signal?: AbortSignal): Promise<OntologyRelease> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${RELEASES_PATH}/${encodeURIComponent(releaseId)}`,
    { signal },
  );
  const mapped = mapOntologyRelease(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Ontology release response was empty');
  }
  return mapped;
}

/** Official getOntologyReleaseStructure: GET /v1/ontologyReleases/{id}/structure. */
export async function getOntologyReleaseStructure(releaseId: string): Promise<OntologyReleaseStructureReport> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${RELEASES_PATH}/${encodeURIComponent(releaseId)}/structure`,
  );
  return mapStructure(asRecord(raw) ?? {}) ?? { violations: [] };
}

/**
 * Official exportOntologyRelease: GET /v1/ontologyReleases/{id}/export.
 * The gated export answers 422 with the validation report as JSON.
 */
export async function exportOntologyRelease(
  releaseId: string,
  format: OntologyReleaseExportFormat,
  options: OntologyReleaseExportOptions = {},
): Promise<string> {
  try {
    return await apiRequest<string>(
      `${RELEASES_PATH}/${encodeURIComponent(releaseId)}/export`,
      {
        query: {
          format,
          includeBoundAssets: options.includeBoundAssets,
          includeInverses: options.includeInverses,
          shaclGate: options.shaclGate,
        },
        headers: { Accept: NATIVE_EXPORT_MEDIA_TYPES[format] },
        response: 'text',
      },
    );
  } catch (error) {
    throw parseGateReport(error);
  }
}

export function parseGateReport(error: unknown): unknown {
  if (!(error instanceof ApiError) || error.status !== 422) {
    return error;
  }
  try {
    const parsed = JSON.parse(error.body) as unknown;
    (error as ApiError & { report?: unknown }).report = parsed;
    return error;
  } catch {
    return error;
  }
}

export function gateValidationReport(error: unknown): OntologyReleaseValidation | undefined {
  const report = (error as { report?: unknown })?.report;
  const rec = asRecord(report);
  if (!rec || !('shacl' in rec)) {
    if (error instanceof ApiError && error.status === 422) {
      const body = asRecord(JSON.parse(error.body || '{}'));
      if (body && 'shacl' in body) {
        return mapOntologyReleaseValidation(body);
      }
    }
    return undefined;
  }
  return mapOntologyReleaseValidation(rec);
}

/** Official previewNativeOntologyImport: POST /v1/ontologies/{id}/imports/preview. */
export async function previewNativeOntologyImport(
  ontologyId: string,
  request: PreviewNativeOntologyImportRequest,
): Promise<{ summary: NativeOntologyImportSummary; changeSet: Record<string, unknown> }> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGIES_PATH}/${encodeURIComponent(ontologyId)}/imports/preview`,
    { method: 'POST', json: request },
  );
  const root = asRecord(raw) ?? {};
  return {
    summary: mapNativeImportSummary(asRecord(root.summary) ?? root),
    changeSet: asRecord(root.changeSet) ?? {},
  };
}

/** Official previewNativeOntologyImportWithoutTarget: POST /v1/ontologies/imports/preview. */
export async function previewNativeOntologyImportWithoutTarget(
  request: PreviewNativeOntologyImportRequest,
): Promise<NativeOntologyImportSummary> {
  const raw = await apiRequest<Record<string, unknown>>(`${ONTOLOGIES_PATH}/imports/preview`, {
    method: 'POST',
    json: request,
  });
  return mapNativeImportSummary(asRecord(raw) ?? {});
}

/** Official detectNativeOntologyImportFormat: POST /v1/ontologies/imports/detect. */
export async function detectNativeOntologyImportFormat(
  request: PreviewNativeOntologyImportRequest,
): Promise<NativeOntologyImportDetection> {
  const raw = await apiRequest<Record<string, unknown>>(`${ONTOLOGIES_PATH}/imports/detect`, {
    method: 'POST',
    json: request,
  });
  const root = asRecord(raw) ?? {};
  return {
    detectedFormat: (asString(root.detectedFormat) as NativeOntologyImportDetection['detectedFormat']) || undefined,
  };
}

export type { OntologyReleaseExportFormat, OntologyReleaseExportOptions };
