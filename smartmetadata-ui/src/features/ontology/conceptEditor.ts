/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { Ontology, OntologyConcept } from '@/types/ontology';
import type { CreateOntologyConceptRequest, JsonPatchOperation } from '@/types/ontologyEdit';
import { ENTITY_NAME_REGEX } from '@/utils/entityName';
import {
  CONCEPT_MAPPING_TYPES,
  compareFields,
  isAbsoluteOntologyIri,
  ONTOLOGY_CONCEPT_TYPES,
  withVersionTest,
  type ConceptMappingType,
  type OfficialConceptMapping,
  type OfficialOntologyConceptType,
} from './ontologyAuthoring';

export interface ConceptMappingFormValue {
  conceptIri: string;
  mappingType: ConceptMappingType;
  schemeIri: string;
  source: string;
}

export interface OntologyConceptFormValues {
  name: string;
  displayName: string;
  description: string;
  iri: string;
  conceptType: OfficialOntologyConceptType;
  synonyms: string[];
  conceptMappings: ConceptMappingFormValue[];
}

function asMappings(concept?: OntologyConcept): ConceptMappingFormValue[] {
  const raw = concept ? (concept as OntologyConcept & { conceptMappings?: unknown }).conceptMappings : undefined;
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .map((item) => {
      if (!item || typeof item !== 'object') {
        return null;
      }
      const record = item as Record<string, unknown>;
      const conceptIri = String(record.conceptIri ?? '');
      const mappingType = String(record.mappingType ?? 'EXACT_MATCH') as ConceptMappingType;
      if (!conceptIri) {
        return null;
      }
      return {
        conceptIri,
        mappingType: CONCEPT_MAPPING_TYPES.includes(mappingType) ? mappingType : 'EXACT_MATCH',
        schemeIri: String(record.schemeIri ?? ''),
        source: String(record.source ?? ''),
      };
    })
    .filter((item): item is ConceptMappingFormValue => item !== null);
}

export function conceptFormValues(concept?: OntologyConcept): OntologyConceptFormValues {
  const conceptType = (concept?.conceptType ?? 'OWL_CLASS') as OfficialOntologyConceptType;
  return {
    name: concept?.name ?? '',
    displayName: concept?.displayName ?? '',
    description: concept?.description ?? '',
    iri: concept?.iri ?? '',
    conceptType: ONTOLOGY_CONCEPT_TYPES.includes(conceptType) ? conceptType : 'OWL_CLASS',
    synonyms: [...(concept?.synonyms ?? [])],
    conceptMappings: asMappings(concept),
  };
}

export function emptyConceptMapping(): ConceptMappingFormValue {
  return { conceptIri: '', mappingType: 'EXACT_MATCH', schemeIri: '', source: '' };
}

export function conceptRequest(
  values: OntologyConceptFormValues,
  ontology: string,
): CreateOntologyConceptRequest & { conceptMappings?: OfficialConceptMapping[] } {
  return {
    name: values.name.trim(),
    ontology,
    conceptType: values.conceptType,
    displayName: values.displayName.trim() || undefined,
    description: values.description.trim() || undefined,
    iri: values.iri.trim() || undefined,
    synonyms: values.synonyms.map((value) => value.trim()).filter(Boolean),
    conceptMappings: values.conceptMappings.map((mapping) => ({
      conceptIri: mapping.conceptIri.trim(),
      mappingType: mapping.mappingType,
      schemeIri: mapping.schemeIri.trim() || undefined,
      source: mapping.source.trim() || undefined,
    })),
  };
}

export function conceptPatch(
  concept: OntologyConcept,
  request: ReturnType<typeof conceptRequest>,
): JsonPatchOperation[] {
  const fields = ['displayName', 'description', 'conceptType', 'synonyms', 'conceptMappings'];
  const current = conceptRequest(conceptFormValues(concept), request.ontology);
  const changes = compareFields(
    current as unknown as Record<string, unknown>,
    request as unknown as Record<string, unknown>,
    fields,
  );
  return withVersionTest((concept as OntologyConcept & { version?: number }).version, changes);
}

export function validateConceptForm(
  values: OntologyConceptFormValues,
  t: (key: string, params?: Record<string, string>) => string,
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!values.name.trim()) {
    errors.name = t('label.field-required', { field: t('label.name') });
  } else if (!ENTITY_NAME_REGEX.test(values.name)) {
    errors.name = t('message.entity-name-validation');
  }
  if (values.iri.trim() && !isAbsoluteOntologyIri(values.iri.trim())) {
    errors.iri = t('message.invalid-concept-iri');
  }
  values.conceptMappings.forEach((mapping, index) => {
    if (!mapping.conceptIri.trim()) {
      errors[`conceptMappings.${index}.conceptIri`] = t('label.field-required', {
        field: t('label.concept-iri'),
      });
    } else if (!isAbsoluteOntologyIri(mapping.conceptIri.trim())) {
      errors[`conceptMappings.${index}.conceptIri`] = t('message.invalid-concept-iri');
    }
    if (mapping.schemeIri.trim() && !isAbsoluteOntologyIri(mapping.schemeIri.trim())) {
      errors[`conceptMappings.${index}.schemeIri`] = t('message.invalid-concept-iri');
    }
  });
  return errors;
}

export function ontologyRef(ontology: Ontology): string {
  return ontology.fullyQualifiedName || ontology.name || ontology.id;
}
