/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { apiRequest } from '@/api/client';
import type { OfficialShaclValidationResult, OntologyExportFormat } from '@/types/ontologyPublication';

const EXPORT_FORMAT_TO_ACCEPT_HEADER: Record<OntologyExportFormat, string> = {
  jsonld: 'application/ld+json',
  ntriples: 'application/n-triples',
  rdfxml: 'application/rdf+xml',
  turtle: 'text/turtle',
};

export const EXPORT_FORMAT_TO_FILE_EXTENSION: Record<OntologyExportFormat, string> = {
  jsonld: 'jsonld',
  ntriples: 'nt',
  rdfxml: 'rdf',
  turtle: 'ttl',
};

export interface ExportGlossaryParams {
  glossaryId: string;
  format?: OntologyExportFormat;
  includeRelations?: boolean;
}

/**
 * Official rdfAPI exportGlossaryAsOntology: GET /v1/rdf/glossary/{id}/export.
 * Returns the serialization as text so the Studio modal can preview and merge.
 */
export async function exportGlossaryAsOntology(params: ExportGlossaryParams): Promise<string> {
  const { glossaryId, format = 'turtle', includeRelations = true } = params;
  return apiRequest<string>(`/v1/rdf/glossary/${encodeURIComponent(glossaryId)}/export`, {
    query: { format, includeRelations },
    headers: { Accept: EXPORT_FORMAT_TO_ACCEPT_HEADER[format] },
    response: 'text',
  });
}

/**
 * Official rdfAPI validateOntologyShapes: POST /v1/rdf/validate.
 * Conformance is the official `om-shacl-conforms` response header.
 */
export async function validateOntologyShapes(params?: {
  entityUri?: string;
  format?: 'turtle' | 'jsonld';
}): Promise<OfficialShaclValidationResult> {
  const { entityUri, format = 'turtle' } = params ?? {};
  let conforms = false;
  const report = await apiRequest<string>('/v1/rdf/validate', {
    method: 'POST',
    query: { entityUri, format },
    headers: {
      Accept: format === 'jsonld' ? 'application/ld+json' : 'text/turtle',
    },
    response: 'text',
    onHeaders: (headers) => {
      conforms = (headers.get('om-shacl-conforms') ?? '').toLowerCase() === 'true';
    },
  });
  return { conforms, report };
}
