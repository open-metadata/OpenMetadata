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
import type { JsonPatchOperation } from '@/types/ontologyEdit';
import type { Paged } from '@/types/admin';
import type {
  CreateOntologyRequest,
  Ontology,
  OntologyAxiom,
  OntologyConcept,
  OntologyConceptBinding,
  OntologyExpression,
  OntologyPack,
  OntologyPackInstallResult,
  OntologyPackInstallationRecord,
  OntologyPackList,
  OntologyProperty,
  OntologyRelease,
} from '@/types/ontology';
import type { CreateOntologyChangeSetRequest, OntologyChangeOperation } from '@/types/ontologyEdit';
import type {
  NativeOntologyDataGraphPage,
  NativeOntologyDataGraphPageRequest,
  OntologyInferenceExplanation,
  OntologyInferenceExplanationRequest,
} from '@/types/ontologyDataGraph';
import { apiRequest } from './client';

/**
 * Official surfaces (openmetadata-ui/.../rest/ontologyAPI.ts):
 * /ontologies for the entity, /ontologyConcepts and /ontologyProperties
 * filtered by the ontology fully qualified name — the studio model
 * (hooks/governance/ontology/useOntologyStudioModel.ts) passes exactly
 * `ontology: ontology.fullyQualifiedName` plus, for concepts, the fields
 * 'conceptMappings,lifecycleStatus,owners,subClasses,superClasses'.
 */
const ONTOLOGIES_PATH = '/v1/ontologies';
const ONTOLOGY_CONCEPTS_PATH = '/v1/ontologyConcepts';
const ONTOLOGY_PROPERTIES_PATH = '/v1/ontologyProperties';

const CONCEPT_FIELDS = 'conceptMappings,lifecycleStatus,owners,subClasses,superClasses';

export interface ListOntologiesQuery {
  limit?: number;
  after?: string;
  before?: string;
  fields?: string;
}

export interface ListOntologyDefinitionsQuery {
  ontology: string;
  limit?: number;
  after?: string;
}

/** A domain/range value arrives either as a plain string or as a ref. */
function refName(value: unknown): string | undefined {
  if (typeof value === 'string') {
    return value || undefined;
  }
  const record = asRecord(value);
  if (!record) {
    return undefined;
  }
  return asString(record.displayName) || asString(record.name) || undefined;
}


function mapPublicationPointer(raw: unknown): OntologyPublicationPointer | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  return {
    releaseId: asString(rec.releaseId) || undefined,
    releaseRevision: asNumber(rec.releaseRevision),
    semanticVersion: asString(rec.semanticVersion) || undefined,
    stage: asString(rec.stage) || undefined,
    activatedAt: asNumber(rec.activatedAt),
  };
}

function mapPublicationStatus(raw: unknown): OntologyPublicationStatus | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  return {
    unpublishedChanges: asNumber(rec.unpublishedChanges),
    reviewLock: asRecord(rec.reviewLock) ?? undefined,
    latest: mapPublicationPointer(rec.latest),
    active: mapPublicationPointer(rec.active),
  };
}

function mapOntology(raw: Record<string, unknown>): Ontology | null {
  const id = asString(raw.id);
  const name = asString(raw.name);
  if (!id && !name) {
    return null;
  }
  return {
    id,
    name,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    owners: mapEntityRefs(raw.owners),
    reviewers: mapEntityRefs(raw.reviewers),
    version: asNumber(raw.version),
    updatedAt: asNumber(raw.updatedAt),
    updatedBy: asString(raw.updatedBy) || undefined,
    iri: asString(raw.iri) || undefined,
    namespace: asString(raw.namespace) || undefined,
    layer: asString(raw.layer) || undefined,
    publicationStatus: mapPublicationStatus(raw.publicationStatus),
    approvalRule: (asString(raw.approvalRule) as Ontology['approvalRule']) || undefined,
    deleted: asBoolean(raw.deleted) ?? undefined,
  };
}

function mapOntologyConcept(raw: Record<string, unknown>): OntologyConcept | null {
  const id = asString(raw.id);
  const name = asString(raw.name);
  if (!id && !name) {
    return null;
  }
  const synonyms = Array.isArray(raw.synonyms)
    ? raw.synonyms.filter((item): item is string => typeof item === 'string')
    : undefined;
  return {
    id,
    name,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    iri: asString(raw.iri) || undefined,
    conceptType: asString(raw.conceptType) || undefined,
    ontology: mapEntityRefs(raw.ontology ? [raw.ontology] : [])[0],
    synonyms,
    superClasses: mapEntityRefs(raw.superClasses),
    subClasses: mapEntityRefs(raw.subClasses),
    conceptMappings: mapEntityRefs(raw.conceptMappings),
    lifecycleStatus: asString(raw.lifecycleStatus) || undefined,
    deprecated: asBoolean(raw.deprecated) ?? undefined,
    owners: mapEntityRefs(raw.owners),
  };
}

function mapOntologyProperty(raw: Record<string, unknown>): OntologyProperty | null {
  const id = asString(raw.id);
  const name = asString(raw.name);
  if (!id && !name) {
    return null;
  }
  const enumValues = Array.isArray(raw.enumValues)
    ? raw.enumValues.filter((item): item is string => typeof item === 'string')
    : undefined;
  return {
    id,
    name,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    iri: asString(raw.iri) || undefined,
    kind: asString(raw.kind) || undefined,
    domain: refName(raw.domain),
    range: refName(raw.range),
    domainIris: iriList(raw.domain),
    rangeIris: iriList(raw.range),
    enumValues,
    unit: asString(raw.unit) || undefined,
    isIdentifier: asBoolean(raw.isIdentifier) ?? undefined,
    owners: mapEntityRefs(raw.owners),
  };
}

/** Domain/range arrive as IRI arrays per the spec; tolerate a lone string. */
function iriList(value: unknown): string[] | undefined {
  if (typeof value === 'string') {
    return value ? [value] : undefined;
  }
  if (Array.isArray(value)) {
    const iris = value.flatMap((item) => {
      if (typeof item === 'string') {
        return item ? [item] : [];
      }
      const name = refName(item);
      return name ? [name] : [];
    });
    return iris.length ? iris : undefined;
  }
  return undefined;
}

/** Structured OWL class expression (type/ontologyExpression.json), recursive. */
function mapOntologyExpression(value: unknown): OntologyExpression | null {
  const rec = asRecord(value);
  if (!rec || !asString(rec.kind)) {
    return null;
  }
  const filler = rec.filler === undefined ? undefined : mapOntologyExpression(rec.filler);
  const operands = Array.isArray(rec.operands)
    ? rec.operands.flatMap((item) => {
        const mapped = mapOntologyExpression(item);
        return mapped ? [mapped] : [];
      })
    : undefined;
  const individualIris = Array.isArray(rec.individualIris)
    ? rec.individualIris.filter((item): item is string => typeof item === 'string')
    : undefined;
  return {
    kind: asString(rec.kind),
    classIri: asString(rec.classIri) || undefined,
    propertyIri: asString(rec.propertyIri) || undefined,
    restrictionKind: asString(rec.restrictionKind) || undefined,
    filler: filler ?? undefined,
    cardinality: asNumber(rec.cardinality),
    individualIri: asString(rec.individualIri) || undefined,
    operands: operands?.length ? operands : undefined,
    individualIris: individualIris?.length ? individualIris : undefined,
  };
}

export function listOntologies(query: ListOntologiesQuery = {}): Promise<Paged<Ontology>> {
  return apiRequest<unknown>(ONTOLOGIES_PATH, {
    query: {
      limit: query.limit,
      after: query.after,
      before: query.before,
      fields: query.fields,
    },
  }).then((payload) => parsePaged(payload, mapOntology));
}

export async function getOntology(id: string): Promise<Ontology> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGIES_PATH}/${encodeURIComponent(id)}`,
    { query: { fields: 'owners,reviewers,publicationStatus,approvalRule' } },
  );
  const mapped = mapOntology(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Ontology response was missing id and name');
  }
  return mapped;
}

export async function getOntologyByName(name: string): Promise<Ontology> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGIES_PATH}/name/${encodeURIComponent(name)}`,
    { query: { fields: 'owners,reviewers,publicationStatus,approvalRule' } },
  );
  const mapped = mapOntology(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Ontology-by-name response was missing id and name');
  }
  return mapped;
}

export async function createOntology(body: CreateOntologyRequest): Promise<Ontology> {
  const raw = await apiRequest<Record<string, unknown>>(ONTOLOGIES_PATH, {
    method: 'POST',
    json: body,
  });
  const mapped = mapOntology(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Create ontology succeeded but the response had no ontology');
  }
  return mapped;
}

/** Official getOntologyReleaseReviews: GET /v1/ontologies/reviews. */
export function getOntologyReleaseReviews(query?: {
  view?: string;
  limit?: number;
  after?: string;
}): Promise<Paged<OntologyRelease>> {
  return apiRequest<unknown>(`${ONTOLOGIES_PATH}/reviews`, {
    query: {
      view: query?.view,
      limit: query?.limit,
      after: query?.after,
    },
  }).then((payload) => parsePaged(payload, mapOntologyRelease));
}

export function listOntologyConcepts(
  query: ListOntologyDefinitionsQuery,
): Promise<Paged<OntologyConcept>> {
  return apiRequest<unknown>(ONTOLOGY_CONCEPTS_PATH, {
    query: {
      ontology: query.ontology,
      limit: query.limit,
      after: query.after,
      fields: CONCEPT_FIELDS,
    },
  }).then((payload) => parsePaged(payload, mapOntologyConcept));
}

export function listOntologyProperties(
  query: ListOntologyDefinitionsQuery,
): Promise<Paged<OntologyProperty>> {
  return apiRequest<unknown>(ONTOLOGY_PROPERTIES_PATH, {
    query: {
      ontology: query.ontology,
      limit: query.limit,
      after: query.after,
    },
  }).then((payload) => parsePaged(payload, mapOntologyProperty));
}

/** Official getOntologyConceptById: GET /v1/ontologyConcepts/{id}. */
export async function getOntologyConcept(id: string): Promise<OntologyConcept> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGY_CONCEPTS_PATH}/${encodeURIComponent(id)}`,
    { query: { fields: CONCEPT_FIELDS } },
  );
  const mapped = mapOntologyConcept(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Ontology concept response was missing id and name');
  }
  return mapped;
}

function mapOntologyAxiom(raw: Record<string, unknown>): OntologyAxiom | null {
  const id = asString(raw.id);
  const name = asString(raw.name);
  if (!id && !name) {
    return null;
  }
  const expressions = Array.isArray(raw.expressions)
    ? raw.expressions.filter((item): item is string => typeof item === 'string')
    : undefined;
  const structuredExpressions = Array.isArray(raw.expressions)
    ? raw.expressions.flatMap((item) => {
        const mapped = mapOntologyExpression(item);
        return mapped ? [mapped] : [];
      })
    : undefined;
  const ontologyRefs = mapEntityRefs(raw.ontology ? [raw.ontology] : []);
  return {
    id,
    name,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    ontology: ontologyRefs[0],
    axiomType: asString(raw.axiomType) || undefined,
    subjectIri: asString(raw.subjectIri) || undefined,
    expressions,
    structuredExpressions: structuredExpressions?.length ? structuredExpressions : undefined,
    propertyIri: asString(raw.propertyIri) || undefined,
    targetIri: asString(raw.targetIri) || undefined,
    literal: asString(raw.literal) || undefined,
    deleted: asBoolean(raw.deleted) ?? undefined,
    owners: mapEntityRefs(raw.owners),
  };
}

/** Official listOntologyAxioms: GET /v1/ontologyAxioms?ontologyId={id}. */
export function listOntologyAxioms(
  query: { ontologyId: string; limit?: number; after?: string },
): Promise<Paged<OntologyAxiom>> {
  return apiRequest<unknown>('/v1/ontologyAxioms', {
    query: { ontologyId: query.ontologyId, limit: query.limit, after: query.after },
  }).then((payload) => parsePaged(payload, mapOntologyAxiom));
}

function mapOntologyRelease(raw: Record<string, unknown>): OntologyRelease | null {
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
    reviewAuthor: asString(raw.reviewAuthor) || undefined,
    reviewTask: asString(raw.reviewTask) || undefined,
    version: asNumber(raw.version),
    changeSummary: (() => {
      const rec = asRecord(raw.changeSummary);
      if (!rec) return undefined;
      return { added: asNumber(rec.added) ?? 0, changed: asNumber(rec.changed) ?? 0, deprecated: asNumber(rec.deprecated), removed: asNumber(rec.removed) ?? 0 };
    })(),
  };
}

/** Official listOntologyReleases: GET /v1/ontologyReleases?ontologyId={id}. */
export function listOntologyReleases(
  query: { ontologyId: string; limit?: number; after?: string },
): Promise<Paged<OntologyRelease>> {
  return apiRequest<unknown>('/v1/ontologyReleases', {
    query: { ontologyId: query.ontologyId, limit: query.limit, after: query.after },
  }).then((payload) => parsePaged(payload, mapOntologyRelease));
}

function mapOntologyPack(raw: Record<string, unknown>): OntologyPack | null {
  const name = asString(raw.name);
  if (!name) {
    return null;
  }
  const modules = Array.isArray(raw.modules)
    ? raw.modules.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec || !asString(rec.name)) {
          return [];
        }
        return [
          {
            id: asString(rec.id) || undefined,
            name: asString(rec.name),
            description: asString(rec.description) || undefined,
            format: asString(rec.format) || undefined,
            conceptCount: asNumber(rec.conceptCount),
            relationshipCount: asNumber(rec.relationshipCount),
            selectedByDefault: asBoolean(rec.selectedByDefault) ?? undefined,
            dependencies: Array.isArray(rec.dependencies)
              ? rec.dependencies.filter((item): item is string => typeof item === 'string')
              : [],
            resourcePath: asString(rec.resourcePath) || undefined,
            sha256: asString(rec.sha256) || undefined,
            sourceUrl: asString(rec.sourceUrl) || undefined,
          },
        ];
      })
    : [];
  return {
    id: asString(raw.id) || undefined,
    name,
    abbreviation: asString(raw.abbreviation) || undefined,
    standard: asString(raw.standard) || undefined,
    industry: asString(raw.industry) || undefined,
    layer: asString(raw.layer) || undefined,
    version: asString(raw.version) || undefined,
    description: asString(raw.description) || undefined,
    license: asString(raw.license) || undefined,
    licenseUrl: asString(raw.licenseUrl) || undefined,
    sourceUrl: asString(raw.sourceUrl) || undefined,
    bundled: asBoolean(raw.bundled) ?? undefined,
    modules,
  };
}

function mapOntologyPackInstallation(raw: Record<string, unknown>): OntologyPackInstallationRecord | null {
  const installationRaw = asRecord(raw.installation) ?? {};
  const packId = asString(installationRaw.packId);
  const ontologyRefs = mapEntityRefs(raw.ontology ? [raw.ontology] : []);
  const ontology = ontologyRefs[0];
  if (!packId || !ontology) {
    return null;
  }
  return {
    installation: {
      packId,
      version: asString(installationRaw.version) || '',
      installedAt: asNumber(installationRaw.installedAt),
      installedBy: asString(installationRaw.installedBy) || undefined,
      license: asString(installationRaw.license) || undefined,
      licenseUrl: asString(installationRaw.licenseUrl) || undefined,
      sourceUrl: asString(installationRaw.sourceUrl) || undefined,
      modules: Array.isArray(installationRaw.modules)
        ? installationRaw.modules.filter((item): item is string => typeof item === 'string')
        : [],
    },
    ontology,
  };
}

/**
 * Official listOntologyPacks: GET /v1/ontologyPacks returns
 * { packs, installations? }.
 */
export async function listOntologyPacks(): Promise<OntologyPackList> {
  const payload = await apiRequest<unknown>('/v1/ontologyPacks');
  const root = asRecord(payload) ?? {};
  const packs = Array.isArray(root.packs) ? root.packs : [];
  const installations = Array.isArray(root.installations) ? root.installations : [];
  return {
    packs: packs.flatMap((item) => {
      const mapped = mapOntologyPack(asRecord(item) ?? {});
      return mapped ? [mapped] : [];
    }),
    installations: installations.flatMap((item) => {
      const mapped = mapOntologyPackInstallation(asRecord(item) ?? {});
      return mapped ? [mapped] : [];
    }),
  };
}

export interface OntologyPackSampleRelation {
  sourceIri: string;
  targetIri: string;
  propertyIri: string;
  label: string;
}

export interface OntologyPackSample {
  packId?: string;
  version?: string;
  moduleIds?: string[];
  conceptCount?: number;
  relationCount?: number;
  /** Official sample concept label; `name` is kept as a compatible alias of `label`. */
  concepts: { name: string; label: string; iri?: string }[];
  relations: OntologyPackSampleRelation[];
}

/** Official sampleOntologyPack: GET /v1/ontologyPacks/{packId}/sample?moduleIds=. */
export async function getOntologyPackSample(
  packId: string,
  moduleIds: string[],
): Promise<OntologyPackSample> {
  const payload = await apiRequest<unknown>(
    `/v1/ontologyPacks/${encodeURIComponent(packId)}/sample`,
    { query: { moduleIds: moduleIds.join(',') } },
  );
  const root = asRecord(payload) ?? {};
  const concepts = Array.isArray(root.concepts)
    ? root.concepts.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        const iri = asString(rec.iri) || undefined;
        const label = asString(rec.label) || asString(rec.name) || asString(rec.displayName) || iri || '';
        return label ? [{ name: label, label, iri }] : [];
      })
    : [];
  const relations = Array.isArray(root.relations)
    ? root.relations.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        const sourceIri = asString(rec.sourceIri);
        const targetIri = asString(rec.targetIri);
        const propertyIri = asString(rec.propertyIri);
        if (!sourceIri || !targetIri || !propertyIri) {
          return [];
        }
        return [
          {
            sourceIri,
            targetIri,
            propertyIri,
            label: asString(rec.label) || '',
          },
        ];
      })
    : [];
  return {
    packId: asString(root.packId) || undefined,
    version: asString(root.version) || undefined,
    moduleIds: Array.isArray(root.moduleIds)
      ? root.moduleIds.filter((item): item is string => typeof item === 'string')
      : undefined,
    conceptCount: asNumber(root.conceptCount),
    relationCount: asNumber(root.relationCount),
    concepts,
    relations,
  };
}

function mapCreateOntologyChangeSetRequest(raw: Record<string, unknown>): CreateOntologyChangeSetRequest {
  const operations = Array.isArray(raw.operations)
    ? (raw.operations.filter((item) => asRecord(item)) as OntologyChangeOperation[])
    : undefined;
  return {
    name: asString(raw.name) || '',
    displayName: asString(raw.displayName) || asString(raw.name) || '',
    description: asString(raw.description) || '',
    glossaries: Array.isArray(raw.glossaries)
      ? raw.glossaries.filter((item): item is string => typeof item === 'string')
      : undefined,
    ontology: asString(raw.ontology) || undefined,
    baseWorkingRevision: asNumber(raw.baseWorkingRevision),
    operations,
    owners: mapEntityRefs(Array.isArray(raw.owners) ? raw.owners : []).map((owner) => ({
      id: owner.id,
      type: owner.type ?? 'user',
    })),
    state: (asString(raw.state) as CreateOntologyChangeSetRequest['state']) || undefined,
    undoCursor: asNumber(raw.undoCursor),
  };
}

/**
 * Official previewNativeOntologyPack: POST /v1/ontologies/{ontologyId}/library/{packId}/preview.
 * The plan must not write; apply happens through useOntologyChangeSetApply.
 */
export async function previewNativeOntologyPack(
  ontologyId: string,
  packId: string,
  request: { moduleIds: string[] },
): Promise<CreateOntologyChangeSetRequest> {
  const raw = await apiRequest<Record<string, unknown>>(
    `/v1/ontologies/${encodeURIComponent(ontologyId)}/library/${encodeURIComponent(packId)}/preview`,
    { method: 'POST', json: request },
  );
  return mapCreateOntologyChangeSetRequest(asRecord(raw) ?? {});
}

/** Official getOntologyConceptBindings: GET /v1/ontologyConcepts/{id}/bindings. */
export async function getOntologyConceptBindings(
  id: string,
  after?: string,
): Promise<{ assets: OntologyConceptBinding[]; after?: string }> {
  const payload = await apiRequest<unknown>(
    `${ONTOLOGY_CONCEPTS_PATH}/${encodeURIComponent(id)}/bindings`,
    { query: { after } },
  );
  const root = asRecord(payload) ?? {};
  const assets = Array.isArray(root.assets)
    ? root.assets.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        const assetRefs = mapEntityRefs(rec.asset ? [rec.asset] : []);
        const columns = Array.isArray(rec.columns)
          ? rec.columns.flatMap((column) => {
              const col = asRecord(column);
              if (!col) {
                return [];
              }
              const propertyRefs = mapEntityRefs(col.property ? [col.property] : []);
              return [
                {
                  columnPath: Array.isArray(col.columnPath)
                    ? col.columnPath.filter((item): item is string => typeof item === 'string')
                    : [],
                  propertyId: asString(col.propertyId) || undefined,
                  property: propertyRefs[0],
                },
              ];
            })
          : undefined;
        return [
          {
            assetType: asString(rec.assetType) || undefined,
            assetId: asString(rec.assetId) || undefined,
            asset: assetRefs[0],
            columnCount: Array.isArray(rec.columns) ? rec.columns.length : undefined,
            columns,
          },
        ];
      })
    : [];
  return { assets, after: asString(root.after) || undefined };
}

/**
 * Official getNativeOntologyDataGraphPage (rest/ontologyAPI.ts): POST
 * /v1/ontologies/{ontologyId}/dataGraph/pages — the native data-mode
 * page endpoint. One request at a time: each response replaces the
 * `loaded` context the next request must carry
 * (see useNativeOntologyDataGraph).
 */
export async function getNativeOntologyDataGraphPage(
  ontologyId: string,
  request: NativeOntologyDataGraphPageRequest,
  signal?: AbortSignal,
): Promise<NativeOntologyDataGraphPage> {
  const raw = await apiRequest<Record<string, unknown>>(
    `${ONTOLOGIES_PATH}/${encodeURIComponent(ontologyId)}/dataGraph/pages`,
    { json: request, signal },
  );
  const clusters = Array.isArray(raw.clusters)
    ? raw.clusters.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        const conceptRefs = mapEntityRefs(rec.concept ? [rec.concept] : []);
        const assets = Array.isArray(rec.assets)
          ? rec.assets.flatMap((assetItem) => {
              const assetRec = asRecord(assetItem);
              if (!assetRec) {
                return [];
              }
              const assetRefs = mapEntityRefs(assetRec.asset ? [assetRec.asset] : []);
              return [
                {
                  asset: assetRefs[0] ?? { name: '' },
                  columnCount: asNumber(assetRec.columnCount) ?? 0,
                  serviceType: asString(assetRec.serviceType) || undefined,
                },
              ];
            })
          : [];
        return [
          {
            concept: conceptRefs[0] ?? { name: '' },
            assetCount: asNumber(rec.assetCount) ?? assets.length,
            assets,
            after: asString(rec.after) || undefined,
          },
        ];
      })
    : undefined;
  const bindings = asRecord(raw.bindings);
  const topology = asRecord(raw.topology) ?? {};
  const loaded = Array.isArray(raw.loaded)
    ? raw.loaded.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        return [
          {
            bindingRevision: asNumber(rec.bindingRevision) ?? 0,
            conceptId: asString(rec.conceptId) || '',
            throughAssetId: asString(rec.throughAssetId) || undefined,
          },
        ];
      })
    : [];
  return {
    bindings: bindings
      ? {
          after: asString(bindings.after) || undefined,
          assets: Array.isArray(bindings.assets)
            ? bindings.assets.flatMap((assetItem) => {
                const assetRec = asRecord(assetItem);
                if (!assetRec) {
                  return [];
                }
                const assetRefs = mapEntityRefs(assetRec.asset ? [assetRec.asset] : []);
                const columns = Array.isArray(assetRec.columns)
                  ? assetRec.columns.flatMap((column) => {
                      const col = asRecord(column);
                      if (!col) {
                        return [];
                      }
                      const propertyRefs = mapEntityRefs(col.property ? [col.property] : []);
                      return [
                        {
                          columnPath: Array.isArray(col.columnPath)
                            ? col.columnPath.filter((p): p is string => typeof p === 'string')
                            : [],
                          propertyId: asString(col.propertyId) || '',
                          property: propertyRefs[0],
                          state: asString(col.state) || undefined,
                        },
                      ];
                    })
                  : [];
                return [
                  {
                    asset: assetRefs[0] ?? { name: '' },
                    assetId: asString(assetRec.assetId) || '',
                    assetType: asString(assetRec.assetType) || '',
                    columns,
                    serviceType: asString(assetRec.serviceType) || undefined,
                  },
                ];
              })
            : [],
          revision: asNumber(bindings.revision) ?? 0,
        }
      : undefined,
    clusters,
    contextFull: raw.contextFull === true,
    loaded,
    nextClusterOffset: asNumber(raw.nextClusterOffset) ?? undefined,
    topology: {
      edges: Array.isArray(topology.edges)
        ? topology.edges.flatMap((edgeItem) => {
            const edgeRec = asRecord(edgeItem);
            if (!edgeRec) {
              return [];
            }
            return [
              {
                fromConceptId: asString(edgeRec.fromConceptId) || '',
                toConceptId: asString(edgeRec.toConceptId) || '',
                propertyIri: asString(edgeRec.propertyIri) || '',
                label: asString(edgeRec.label) || undefined,
              },
            ];
          })
        : [],
      lineageEdges: Array.isArray(topology.lineageEdges)
        ? topology.lineageEdges.flatMap((edgeItem) => {
            const edgeRec = asRecord(edgeItem);
            if (!edgeRec) {
              return [];
            }
            return [
              {
                fromEntity: asString(edgeRec.fromEntity) || '',
                toEntity: asString(edgeRec.toEntity) || '',
              },
            ];
          })
        : [],
      after: asString(topology.after) || undefined,
    },
  };
}

/**
 * Official explainOntologyInference (rest/ontologyAPI.ts): POST
 * /v1/ontologies/reasoning/explanations. Response shape follows the spec
 * (api/data/ontologyInferenceExplanation.json).
 */
export async function explainOntologyInference(
  request: OntologyInferenceExplanationRequest,
): Promise<OntologyInferenceExplanation> {
  const raw = await apiRequest<Record<string, unknown>>(
    '/v1/ontology/reasoning/explanations',
    { json: request },
  );
  const glossaryRefs = mapEntityRefs(raw.glossary ? [raw.glossary] : []);
  const statement = asRecord(raw.statement);
  const explanations = Array.isArray(raw.explanations)
    ? raw.explanations.flatMap((item) => {
        const rec = asRecord(item);
        if (!rec) {
          return [];
        }
        const rule = asRecord(rec.rule) ?? {};
        return [
          {
            graphUri: asString(rec.graphUri) || '',
            rule: {
              name: asString(rule.name) || '',
              displayName: asString(rule.displayName) || undefined,
              description: asString(rule.description) || undefined,
            },
            tripleCount: asNumber(rec.tripleCount) ?? 0,
            lastMaterializedAt: asNumber(rec.lastMaterializedAt) ?? undefined,
          },
        ];
      })
    : [];
  return {
    glossary: glossaryRefs[0],
    statement: statement
      ? {
          subject: asString(statement.subject) || undefined,
          predicate: asString(statement.predicate) || undefined,
          object: asString(statement.object) || undefined,
        }
      : undefined,
    asserted: asBoolean(raw.asserted) ?? undefined,
    inferred: asBoolean(raw.inferred) ?? undefined,
    explanations,
  };
}

/** Official patchOntology: PATCH /v1/ontologies/{id} (JSON Patch). */
export async function patchOntology(id: string, patch: JsonPatchOperation[]): Promise<Ontology> {
  const raw = await apiRequest<unknown>(
    `${ONTOLOGIES_PATH}/${encodeURIComponent(id)}`,
    {
      method: 'PATCH',
      json: patch,
      contentType: 'application/json-patch+json',
    },
  );
  const mapped = mapOntology(asRecord(raw) ?? {});
  if (!mapped) {
    throw new Error('Ontology patch response was missing a usable entity');
  }
  return mapped;
}
