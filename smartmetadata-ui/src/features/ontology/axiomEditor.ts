/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { OntologyAxiom } from '@/types/ontology';
import type { CreateOntologyAxiomRequest, JsonPatchOperation } from '@/types/ontologyEdit';
import { ENTITY_NAME_REGEX } from '@/utils/entityName';
import {
  AXIOM_LABELS,
  AXIOM_TYPES,
  compareFields,
  isAbsoluteOntologyIri,
  withVersionTest,
  type OfficialAxiomType,
  type OfficialOntologyExpression,
} from './ontologyAuthoring';

export interface OntologyAxiomFormState {
  axiomType: OfficialAxiomType;
  description: string;
  displayName: string;
  expressions: OfficialOntologyExpression[];
  literalDatatypeIri: string;
  literalValue: string;
  name: string;
  propertyIri: string;
  subjectIri: string;
  targetIri: string;
}

export const EMPTY_AXIOM_FORM: OntologyAxiomFormState = {
  axiomType: 'SUBCLASS_OF',
  description: '',
  displayName: '',
  expressions: [],
  literalDatatypeIri: '',
  literalValue: '',
  name: '',
  propertyIri: '',
  subjectIri: '',
  targetIri: '',
};

export function isClassExpressionAxiom(axiomType: OfficialAxiomType): boolean {
  return (
    axiomType === 'CLASS_ASSERTION' ||
    axiomType === 'DISJOINT_WITH' ||
    axiomType === 'EQUIVALENT_CLASS' ||
    axiomType === 'SUBCLASS_OF'
  );
}

function optional(value: string): string | undefined {
  const trimmed = value.trim();
  return trimmed || undefined;
}

function asExpressions(axiom?: OntologyAxiom): OfficialOntologyExpression[] {
  const record = axiom as (OntologyAxiom & { structuredExpressions?: OfficialOntologyExpression[] }) | undefined;
  const structured = record?.structuredExpressions;
  if (Array.isArray(structured) && structured.length > 0) {
    return structured;
  }
  const raw = record?.expressions as unknown;
  if (Array.isArray(raw) && raw.some((item) => item && typeof item === 'object')) {
    return raw as OfficialOntologyExpression[];
  }
  return [];
}

function asLiteral(axiom?: OntologyAxiom): { value: string; datatypeIri: string } {
  const raw = (axiom as (OntologyAxiom & { literal?: unknown }) | undefined)?.literal;
  if (raw && typeof raw === 'object') {
    const record = raw as Record<string, unknown>;
    return { value: String(record.value ?? ''), datatypeIri: String(record.datatypeIri ?? '') };
  }
  return { value: typeof raw === 'string' ? raw : '', datatypeIri: '' };
}

export function axiomFormValues(axiom?: OntologyAxiom): OntologyAxiomFormState {
  if (!axiom) {
    return { ...EMPTY_AXIOM_FORM, expressions: [] };
  }
  const axiomType = (axiom.axiomType ?? 'SUBCLASS_OF') as OfficialAxiomType;
  const literal = asLiteral(axiom);
  return {
    axiomType: AXIOM_TYPES.includes(axiomType) ? axiomType : 'SUBCLASS_OF',
    description: axiom.description ?? '',
    displayName: axiom.displayName ?? '',
    expressions: asExpressions(axiom),
    literalDatatypeIri: literal.datatypeIri,
    literalValue: literal.value,
    name: axiom.name ?? '',
    propertyIri: axiom.propertyIri ?? '',
    subjectIri: axiom.subjectIri ?? '',
    targetIri: axiom.targetIri ?? '',
  };
}

export function resetAxiomShape(form: OntologyAxiomFormState, axiomType: OfficialAxiomType): OntologyAxiomFormState {
  return {
    ...form,
    axiomType,
    expressions: isClassExpressionAxiom(axiomType) ? form.expressions : [],
    propertyIri: isClassExpressionAxiom(axiomType) ? '' : form.propertyIri,
    targetIri: axiomType === 'OBJECT_PROPERTY_ASSERTION' ? form.targetIri : '',
    literalValue: axiomType === 'DATA_PROPERTY_ASSERTION' ? form.literalValue : '',
    literalDatatypeIri: axiomType === 'DATA_PROPERTY_ASSERTION' ? form.literalDatatypeIri : '',
  };
}

export function buildOntologyAxiomRequest(
  ontologyFqn: string,
  form: OntologyAxiomFormState,
): CreateOntologyAxiomRequest & Record<string, unknown> {
  return {
    axiomType: form.axiomType,
    description: form.description.trim(),
    displayName: form.displayName.trim(),
    expressions:
      isClassExpressionAxiom(form.axiomType) && form.expressions.length ? form.expressions : undefined,
    ontology: ontologyFqn,
    literal:
      form.axiomType === 'DATA_PROPERTY_ASSERTION'
        ? {
            datatypeIri: optional(form.literalDatatypeIri),
            value: form.literalValue,
          }
        : undefined,
    name: form.name.trim(),
    propertyIri: isClassExpressionAxiom(form.axiomType) ? undefined : optional(form.propertyIri),
    provenance: 'Manual',
    subjectIri: form.subjectIri.trim(),
    targetIri: form.axiomType === 'OBJECT_PROPERTY_ASSERTION' ? optional(form.targetIri) : undefined,
  };
}

export function isOntologyAxiomReady(form: OntologyAxiomFormState): boolean {
  return Boolean(
    form.name.trim() && form.displayName.trim() && form.description.trim() && form.subjectIri.trim(),
  );
}

export function axiomPatch(
  axiom: OntologyAxiom,
  request: ReturnType<typeof buildOntologyAxiomRequest>,
): JsonPatchOperation[] {
  const fields = [
    'displayName',
    'description',
    'axiomType',
    'subjectIri',
    'expressions',
    'propertyIri',
    'targetIri',
    'literal',
  ];
  const current = buildOntologyAxiomRequest(
    String(request.ontology),
    axiomFormValues(axiom),
  );
  const changes = compareFields(
    current as Record<string, unknown>,
    request as Record<string, unknown>,
    fields,
  );
  return withVersionTest((axiom as OntologyAxiom & { version?: number }).version, changes);
}

export function validateAxiomForm(
  values: OntologyAxiomFormState,
  t: (key: string, params?: Record<string, string>) => string,
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!values.name.trim()) {
    errors.name = t('label.field-required', { field: t('label.name') });
  } else if (!ENTITY_NAME_REGEX.test(values.name)) {
    errors.name = t('message.entity-name-validation');
  }
  if (!values.displayName.trim()) {
    errors.displayName = t('label.field-required', { field: t('label.display-name') });
  }
  if (!values.description.trim()) {
    errors.description = t('label.field-required', { field: t('label.description') });
  }
  if (!values.subjectIri.trim()) {
    errors.subjectIri = t('label.field-required', { field: t('label.subject') });
  } else if (!isAbsoluteOntologyIri(values.subjectIri.trim())) {
    errors.subjectIri = t('message.invalid-concept-iri');
  }
  if (!isClassExpressionAxiom(values.axiomType) && values.propertyIri.trim() && !isAbsoluteOntologyIri(values.propertyIri.trim())) {
    errors.propertyIri = t('message.invalid-concept-iri');
  }
  if (values.axiomType === 'OBJECT_PROPERTY_ASSERTION' && values.targetIri.trim() && !isAbsoluteOntologyIri(values.targetIri.trim())) {
    errors.targetIri = t('message.invalid-concept-iri');
  }
  return errors;
}

export { AXIOM_LABELS };
