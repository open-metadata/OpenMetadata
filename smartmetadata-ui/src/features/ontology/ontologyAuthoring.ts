/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { JsonPatchOperation } from '@/types/ontologyEdit';

export const ONTOLOGY_LAYERS = ['L1', 'L2', 'L3'] as const;
export type OntologyLayer = (typeof ONTOLOGY_LAYERS)[number];

export const ONTOLOGY_CONCEPT_TYPES = ['OWL_CLASS', 'SKOS_CONCEPT', 'BOTH'] as const;
export type OfficialOntologyConceptType = (typeof ONTOLOGY_CONCEPT_TYPES)[number];

export const CONCEPT_MAPPING_TYPES = [
  'BROAD_MATCH',
  'CLOSE_MATCH',
  'EXACT_MATCH',
  'NARROW_MATCH',
  'RELATED_MATCH',
  'SAME_AS',
] as const;
export type ConceptMappingType = (typeof CONCEPT_MAPPING_TYPES)[number];

export const PROPERTY_KINDS = ['OBJECT', 'DATA', 'ANNOTATION'] as const;
export type OfficialPropertyKind = (typeof PROPERTY_KINDS)[number];

export const PROPERTY_CHARACTERISTICS = [
  'ASYMMETRIC',
  'FUNCTIONAL',
  'INVERSE_FUNCTIONAL',
  'IRREFLEXIVE',
  'REFLEXIVE',
  'SYMMETRIC',
  'TRANSITIVE',
] as const;
export type PropertyCharacteristic = (typeof PROPERTY_CHARACTERISTICS)[number];

export const AXIOM_TYPES = [
  'CLASS_ASSERTION',
  'DATA_PROPERTY_ASSERTION',
  'DISJOINT_WITH',
  'EQUIVALENT_CLASS',
  'OBJECT_PROPERTY_ASSERTION',
  'SUBCLASS_OF',
] as const;
export type OfficialAxiomType = (typeof AXIOM_TYPES)[number];

export const EXPRESSION_KINDS = [
  'NAMED_CLASS',
  'INTERSECTION',
  'UNION',
  'ONE_OF',
  'RESTRICTION',
] as const;
export type OfficialExpressionKind = (typeof EXPRESSION_KINDS)[number];

export const RESTRICTION_KINDS = ['SOME', 'ONLY', 'VALUE', 'MIN', 'MAX', 'EXACT'] as const;
export type OfficialRestrictionKind = (typeof RESTRICTION_KINDS)[number];

export const AXIOM_LABELS: Record<OfficialAxiomType, string> = {
  CLASS_ASSERTION: 'label.ontology-class-membership',
  DATA_PROPERTY_ASSERTION: 'label.ontology-data-property-fact',
  DISJOINT_WITH: 'label.disjoint-with',
  EQUIVALENT_CLASS: 'label.equivalent-to',
  OBJECT_PROPERTY_ASSERTION: 'label.ontology-object-property-fact',
  SUBCLASS_OF: 'label.subclass-of',
};

export interface OfficialConceptMapping {
  conceptIri: string;
  mappingType: ConceptMappingType;
  schemeIri?: string;
  source?: string;
}

export interface OfficialOntologyExpression {
  kind: OfficialExpressionKind;
  classIri?: string;
  propertyIri?: string;
  restrictionKind?: OfficialRestrictionKind;
  cardinality?: number;
  filler?: OfficialOntologyExpression;
  individualIri?: string;
  individualIris?: string[];
  operands?: OfficialOntologyExpression[];
  literal?: { value: string; datatypeIri?: string };
}

export function isAbsoluteOntologyIri(value: string): boolean {
  try {
    return Boolean(new URL(value).protocol);
  } catch {
    return false;
  }
}

function stable(value: unknown): string {
  if (value === undefined) {
    return '__undefined__';
  }
  return JSON.stringify(value);
}

export function compareFields(
  from: Record<string, unknown>,
  to: Record<string, unknown>,
  fields: string[],
): JsonPatchOperation[] {
  const operations: JsonPatchOperation[] = [];
  for (const field of fields) {
    const left = from[field];
    const right = to[field];
    if (stable(left) === stable(right)) {
      continue;
    }
    if (right === undefined) {
      operations.push({ op: 'remove', path: `/${field}` });
    } else if (left === undefined) {
      operations.push({ op: 'add', path: `/${field}`, value: right });
    } else {
      operations.push({ op: 'replace', path: `/${field}`, value: right });
    }
  }
  return operations;
}

export function withVersionTest(
  version: number | undefined,
  changes: JsonPatchOperation[],
): JsonPatchOperation[] {
  return version === undefined
    ? changes
    : [{ op: 'test', path: '/version', value: version }, ...changes];
}

export function iriLines(value: string): string[] {
  return value
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean);
}
