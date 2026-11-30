/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { EntityRef } from './api';

/**
 * Ontology entity shape (openmetadata-spec entity/data/ontology.json):
 * identity + description + iri/namespace/layer + owners/reviewers +
 * publicationStatus. Concepts and properties are separate collections
 * filtered by the ontology fqn.
 */
export interface Ontology {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  owners: EntityRef[];
  reviewers: EntityRef[];
  version?: number;
  updatedAt?: number;
  updatedBy?: string;
  iri?: string;
  namespace?: string;
  layer?: string;
  publicationStatus?: OntologyPublicationStatus;
  approvalRule?: 'AllReviewers' | 'AnyReviewer';
  deleted?: boolean;
}

export interface OntologyPublicationPointer {
  releaseId?: string;
  releaseRevision?: number;
  semanticVersion?: string;
  stage?: string;
  activatedAt?: number;
}

/** Official type/ontologyPublicationStatus.json on the entity field. */
export interface OntologyPublicationStatus {
  unpublishedChanges?: number;
  reviewLock?: Record<string, unknown>;
  latest?: OntologyPublicationPointer;
  active?: OntologyPublicationPointer;
}

export interface OntologyConcept {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  iri?: string;
  conceptType?: string;
  /** Owning ontology (spec entity/data/ontologyConcept.json). */
  ontology?: EntityRef;
  synonyms?: string[];
  superClasses?: EntityRef[];
  subClasses?: EntityRef[];
  lifecycleStatus?: string;
  /** Mappings to external vocabularies (spec entity/data/ontologyConcept.json). */
  conceptMappings?: EntityRef[];
  deprecated?: boolean;
  owners: EntityRef[];
}

export interface OntologyProperty {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  iri?: string;
  kind?: string;
  domain?: string;
  range?: string;
  /**
   * Full domain/range IRI arrays (openmetadata-spec
   * entity/data/ontologyProperty.json: domain/range are arrays of semantic
   * IRIs). The single-string `domain`/`range` above stay as the table's
   * display values; the arrays feed the graph edge builder, which must
   * resolve domain/range by IRI, not by display name.
   */
  domainIris?: string[];
  rangeIris?: string[];
  enumValues?: string[];
  unit?: string;
  isIdentifier?: boolean;
  /** Soft-delete flag (openmetadata-spec entity/data/ontologyProperty.json). */
  deleted?: boolean;
  owners: EntityRef[];
}

/**
 * OWL class expression (openmetadata-spec type/ontologyExpression.json):
 * kind NAMED_CLASS carries classIri; RESTRICTION carries propertyIri,
 * restrictionKind and a filler expression; INTERSECTION/UNION carry
 * operands; ONE_OF carries individualIris. The graph edge builder reads
 * the structured form; the legacy string `expressions` on the axiom keeps
 * only string items for display.
 */
export interface OntologyExpression {
  kind?: string;
  classIri?: string;
  propertyIri?: string;
  restrictionKind?: string;
  filler?: OntologyExpression;
  cardinality?: number;
  individualIri?: string;
  operands?: OntologyExpression[];
  individualIris?: string[];
}

/**
 * Axiom (openmetadata-spec entity/data/ontologyAxiom.json): a statement
 * about an ontology's concepts, e.g. a subclass or property restriction.
 */
export interface OntologyAxiom {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  ontology?: EntityRef;
  axiomType?: string;
  subjectIri?: string;
  expressions?: string[];
  /** Structured class expressions, kept for the graph edge builder. */
  structuredExpressions?: OntologyExpression[];
  propertyIri?: string;
  targetIri?: string;
  literal?: string;
  /** Deleted axioms assert no relation (official getModelRelations skips them). */
  deleted?: boolean;
  owners: EntityRef[];
}

/**
 * Sealed release (openmetadata-spec entity/data/ontologyRelease.json):
 * a published snapshot of an ontology.
 */
export interface OntologyRelease {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  ontology?: EntityRef;
  semanticVersion?: string;
  releaseNotes?: string;
  sealedAt?: number;
  sealedBy?: string;
  memberCount?: number;
  entityStatus?: string;
  owners: EntityRef[];
  reviewers: EntityRef[];
  contentDigest?: string;
  releaseRevision?: number;
  sourceWorkingRevision?: number;
  baseReleaseId?: string;
  changeSummary?: { added: number; changed: number; deprecated?: number; removed: number };
  reviewAuthor?: string;
  reviewTask?: string;
  version?: number;
}

/** Library pack module (openmetadata-spec type/ontologyPackModule.json). */
export interface OntologyPackModule {
  id?: string;
  name: string;
  description?: string;
  format?: string;
  conceptCount?: number;
  relationshipCount?: number;
  selectedByDefault?: boolean;
  /** Official ontologyPackModule.dependencies. */
  dependencies?: string[];
  resourcePath?: string;
  sha256?: string;
  sourceUrl?: string;
}

/** Library pack manifest (openmetadata-spec api/data/ontologyPackManifest.json). */
export interface OntologyPack {
  id?: string;
  name: string;
  abbreviation?: string;
  standard?: string;
  industry?: string;
  layer?: string;
  version?: string;
  description?: string;
  license?: string;
  licenseUrl?: string;
  sourceUrl?: string;
  bundled?: boolean;
  modules: OntologyPackModule[];
}

/** Official type/ontologyPackInstallationRecord.json. */
export interface OntologyPackInstallation {
  packId: string;
  version: string;
  installedAt?: number;
  installedBy?: string;
  license?: string;
  licenseUrl?: string;
  sourceUrl?: string;
  modules: string[];
}

export interface OntologyPackInstallationRecord {
  installation: OntologyPackInstallation;
  ontology: EntityRef;
}

/** Official listOntologyPacks payload: { packs, installations? }. */
export interface OntologyPackList {
  packs: OntologyPack[];
  installations?: OntologyPackInstallationRecord[];
}

/** Official api/data/ontologyPackInstallResult.json. */
export interface OntologyPackInstallResult {
  packId?: string;
  version?: string;
  moduleIds: string[];
  targetGlossaryName?: string;
  dryRun?: boolean;
  conceptCount?: number;
  relationshipCount?: number;
  importResults?: Record<string, unknown>[];
  installation?: Record<string, unknown>;
}

/** One bound catalog asset of a concept (type/ontologyConceptBindingsResponse.json). */
export interface OntologyConceptBinding {
  assetType?: string;
  assetId?: string;
  asset?: EntityRef;
  columnCount?: number;
  /** Bound columns (assetBinding.columns): the inspector needs the
   * property ids to list properties a binding uses that the concept
   * does not declare. */
  columns?: Array<{ columnPath: string[]; propertyId?: string; property?: EntityRef }>;
}

/**
 * Create contract (openmetadata-spec api/data/createOntology.json):
 * only name, iri and namespace are required.
 */
export interface CreateOntologyRequest {
  name: string;
  iri: string;
  namespace: string;
  displayName?: string;
  description?: string;
  /** Official CreateOntology.layer; native library install stamps the pack layer. */
  layer?: string;
  /** Official CreateOntology.owners; native import stamps the current user. */
  owners?: { id: string; type: string }[];
}
