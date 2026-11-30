/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { OntologyProperty } from '@/types/ontology';
import type { CreateOntologyPropertyRequest, JsonPatchOperation } from '@/types/ontologyEdit';
import { ENTITY_NAME_REGEX } from '@/utils/entityName';
import {
  compareFields,
  iriLines,
  isAbsoluteOntologyIri,
  PROPERTY_CHARACTERISTICS,
  PROPERTY_KINDS,
  withVersionTest,
  type OfficialPropertyKind,
  type PropertyCharacteristic,
} from './ontologyAuthoring';

export interface PropertyEnumValueForm {
  value: string;
  datatypeIri: string;
}

export interface OntologyPropertyFormValues {
  name: string;
  displayName: string;
  description: string;
  iri: string;
  kind: OfficialPropertyKind;
  domain: string;
  range: string;
  inverse: string;
  propertyChain: string;
  disjointWith: string;
  characteristics: PropertyCharacteristic[];
  enumValues: PropertyEnumValueForm[];
  unit: string;
  isIdentifier: boolean;
}

function asStringArray(value: unknown): string[] {
  if (Array.isArray(value)) {
    return value.map((item) => String(item)).filter(Boolean);
  }
  if (typeof value === 'string' && value.trim()) {
    return [value.trim()];
  }
  return [];
}

function asEnumValues(value: unknown): PropertyEnumValueForm[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.map((item) => {
    if (item && typeof item === 'object') {
      const record = item as Record<string, unknown>;
      return { value: String(record.value ?? ''), datatypeIri: String(record.datatypeIri ?? '') };
    }
    return { value: String(item ?? ''), datatypeIri: '' };
  });
}

export function propertyFormValues(property?: Partial<OntologyProperty>): OntologyPropertyFormValues {
  const record = (property ?? {}) as OntologyProperty & {
    inverse?: string;
    propertyChain?: string[];
    disjointWith?: string[];
    characteristics?: PropertyCharacteristic[];
    domainIris?: string[];
    rangeIris?: string[];
    version?: number;
  };
  const kind = (record.kind ?? 'OBJECT') as OfficialPropertyKind;
  const characteristics = (record.characteristics ?? []).filter((item): item is PropertyCharacteristic =>
    PROPERTY_CHARACTERISTICS.includes(item as PropertyCharacteristic),
  );
  return {
    name: record.name ?? '',
    displayName: record.displayName ?? '',
    description: record.description ?? '',
    iri: record.iri ?? '',
    kind: PROPERTY_KINDS.includes(kind) ? kind : 'OBJECT',
    domain: (record.domainIris ?? asStringArray(record.domain)).join('\n'),
    range: (record.rangeIris ?? asStringArray(record.range)).join('\n'),
    inverse: record.inverse ?? '',
    propertyChain: (record.propertyChain ?? []).join('\n'),
    disjointWith: (record.disjointWith ?? []).join('\n'),
    characteristics,
    enumValues: asEnumValues(record.enumValues),
    unit: record.unit ?? '',
    isIdentifier: Boolean(record.isIdentifier),
  };
}

export function propertyRequest(
  values: OntologyPropertyFormValues,
  ontology: string,
): CreateOntologyPropertyRequest & Record<string, unknown> {
  const request: CreateOntologyPropertyRequest & Record<string, unknown> = {
    name: values.name.trim(),
    displayName: values.displayName.trim() || undefined,
    description: values.description.trim() || undefined,
    iri: values.iri.trim() || undefined,
    kind: values.kind,
    ontology,
    domain: iriLines(values.domain),
    range: iriLines(values.range),
  };
  if (values.kind !== 'ANNOTATION') {
    request.disjointWith = iriLines(values.disjointWith);
    request.characteristics = values.characteristics.filter(
      (value) => values.kind === 'OBJECT' || value === 'FUNCTIONAL',
    );
  }
  if (values.kind === 'OBJECT') {
    request.inverse = values.inverse.trim() || undefined;
    request.propertyChain = iriLines(values.propertyChain);
  }
  if (values.kind === 'DATA') {
    request.enumValues = values.enumValues.map((item) => ({
      value: item.value,
      datatypeIri: item.datatypeIri.trim() || undefined,
    }));
    request.unit = values.unit.trim() || undefined;
    request.isIdentifier = values.isIdentifier;
  }
  return request;
}

export function propertyPatch(
  property: OntologyProperty,
  request: ReturnType<typeof propertyRequest>,
): JsonPatchOperation[] {
  const fields = [
    'displayName',
    'description',
    'kind',
    'domain',
    'range',
    'inverse',
    'propertyChain',
    'disjointWith',
    'characteristics',
    'enumValues',
    'unit',
    'isIdentifier',
  ];
  const current = propertyRequest(
    propertyFormValues(property),
    (request as { ontology: string }).ontology,
  );
  const changes = compareFields(
    current as Record<string, unknown>,
    request as Record<string, unknown>,
    fields,
  );
  return withVersionTest((property as OntologyProperty & { version?: number }).version, changes);
}

export function validatePropertyForm(
  values: OntologyPropertyFormValues,
  t: (key: string, params?: Record<string, string>) => string,
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!values.name.trim()) {
    errors.name = t('label.field-required', { field: t('label.name') });
  } else if (!ENTITY_NAME_REGEX.test(values.name)) {
    errors.name = t('message.entity-name-validation');
  }
  const check = (value: string, key: string, multiple = false) => {
    const valid = multiple
      ? iriLines(value).every(isAbsoluteOntologyIri)
      : !value.trim() || isAbsoluteOntologyIri(value.trim());
    if (!valid) {
      errors[key] = t('message.invalid-concept-iri');
    }
  };
  check(values.iri, 'iri');
  check(values.domain, 'domain', true);
  check(values.range, 'range', true);
  if (values.kind !== 'ANNOTATION') {
    check(values.disjointWith, 'disjointWith', true);
  }
  if (values.kind === 'OBJECT') {
    check(values.inverse, 'inverse');
    check(values.propertyChain, 'propertyChain', true);
  }
  return errors;
}
