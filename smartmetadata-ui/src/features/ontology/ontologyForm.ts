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
import type { Ontology } from '@/types/ontology';
import type { JsonPatchOperation } from '@/types/ontologyEdit';
import {
  compareFields,
  isAbsoluteOntologyIri,
  ONTOLOGY_LAYERS,
  type OntologyLayer,
} from './ontologyAuthoring';

export interface OntologyFormValues {
  name: string;
  displayName: string;
  description: string;
  iri: string;
  namespace: string;
  layer: OntologyLayer;
  owners: EntityRef[];
  reviewers: EntityRef[];
}

const USER_NAMESPACE_SEGMENT = 'onto';
const PREFIX_LENGTH = 8;
const PREFIX_FALLBACK = 'onto';
const PREFIX_PATTERN = /^[A-Za-z0-9_][A-Za-z0-9._-]*$/;

export function ontologyFormValues(ontology?: Ontology): OntologyFormValues {
  const record = ontology as (Ontology & {
    namespace?: string;
    layer?: string;
    reviewers?: EntityRef[];
  }) | undefined;
  const layer = (record?.layer ?? 'L3') as OntologyLayer;
  return {
    name: record?.name ?? '',
    displayName: record?.displayName ?? '',
    description: record?.description ?? '',
    iri: record?.iri ?? '',
    namespace: record?.namespace ?? '',
    layer: ONTOLOGY_LAYERS.includes(layer) ? layer : 'L3',
    owners: [...(record?.owners ?? [])],
    reviewers: [...(record?.reviewers ?? [])],
  };
}

export function ontologyRequest(values: OntologyFormValues): Record<string, unknown> {
  return {
    name: values.name.trim(),
    displayName: values.displayName.trim() || undefined,
    description: values.description.trim() || undefined,
    iri: values.iri.trim(),
    namespace: values.namespace.trim(),
    layer: values.layer,
    owners: values.owners,
    reviewers: values.reviewers,
  };
}

export function derivePrefix(name: string): string {
  return name.toLowerCase().replaceAll(/[^a-z]/g, '').slice(0, PREFIX_LENGTH) || PREFIX_FALLBACK;
}

export function isValidPrefix(prefix: string): boolean {
  return PREFIX_PATTERN.test(prefix);
}

/** ADR:2026-10-30-studio-created-ontologies-take-onto-iris */
export function ontologyIris(baseUri: string, prefix: string): { iri: string; namespace: string } {
  const iri = `${baseUri.replace(/\/+$/, '')}/${USER_NAMESPACE_SEGMENT}/${prefix}`;
  return { iri, namespace: `${iri}#` };
}

/** Official CreateOntology payload: derived IRI/namespace, optional owner. */
export function newOntologyRequest(
  draft: { name: string; description: string; baseUri: string; prefix: string },
  currentUserId?: string,
): {
  name: string;
  description?: string;
  iri: string;
  namespace: string;
  owners?: { id: string; type: string }[];
} {
  const iris = ontologyIris(draft.baseUri, draft.prefix);
  return {
    name: draft.name.trim(),
    description: draft.description.trim() || undefined,
    iri: iris.iri,
    namespace: iris.namespace,
    owners: currentUserId ? [{ id: currentUserId, type: 'user' }] : undefined,
  };
}

export function ontologyPatch(ontology: Ontology, values: OntologyFormValues): JsonPatchOperation[] {
  const fields = ['displayName', 'description', 'namespace', 'layer', 'owners', 'reviewers'];
  const current = ontologyRequest(ontologyFormValues(ontology));
  const next = ontologyRequest(values);
  const from: Record<string, unknown> = {};
  const to: Record<string, unknown> = {};
  for (const field of fields) {
    if (current[field] !== undefined) {
      from[field] = current[field];
    }
    if (next[field] !== undefined) {
      to[field] = next[field];
    }
  }
  return [
    { op: 'test', path: '/version', value: (ontology as Ontology & { version?: number }).version },
    ...compareFields(from, to, fields),
  ];
}

export function validateOntologyForm(
  values: OntologyFormValues,
  t: (key: string, params?: Record<string, string>) => string,
  editing: boolean,
): Record<string, string> {
  const errors: Record<string, string> = {};
  const iriRule = (value: string, key: string, required: boolean) => {
    if (!value.trim()) {
      if (required && !editing) {
        errors[key] = t('label.field-required', { field: t(key === 'iri' ? 'label.ontology-iri' : 'label.namespace') });
      }
      return;
    }
    if (!isAbsoluteOntologyIri(value.trim())) {
      errors[key] = t('message.invalid-concept-iri');
    }
  };
  if (!values.name.trim()) {
    errors.name = t('label.field-required', { field: t('label.name') });
  }
  iriRule(values.iri, 'iri', true);
  iriRule(values.namespace, 'namespace', true);
  return errors;
}
