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
 * Official OntologyImportFormat (importExportAPI.ts). JSON-LD is
 * intentionally excluded — the official backend rejects it (remote
 * @context resolution is an SSRF risk).
 */
export type OntologyImportFormat = 'turtle' | 'rdfxml' | 'ntriples';

/**
 * Official OntologyImportResult (importExportAPI.ts).
 */
export interface OntologyImportResult {
  dryRun: boolean;
  glossariesCreated: number;
  termsCreated: number;
  termsUpdated: number;
  relationsAdded: number;
  conceptMappingsAdded: number;
  customPropertiesCreated: number;
  relationTypesRegistered: number;
  messages: string[];
}

/** Official ONTOLOGY_IMPORT_FORMAT_LABEL (OntologyImportUtils.ts). */
export const ONTOLOGY_IMPORT_FORMAT_LABEL: Record<OntologyImportFormat, string> = {
  ntriples: 'N-Triples',
  rdfxml: 'RDF/XML',
  turtle: 'Turtle',
};

function looksLikeRdfXml(content: string): boolean {
  const head = content.trimStart();
  return head.startsWith('<?xml') || head.startsWith('<rdf:RDF') || head.startsWith('<RDF');
}

/**
 * Official detectOntologyImportFormat (OntologyImportUtils.ts).
 * Prefer the file extension; `.owl` is sniffed from content because it
 * is not tied to one serialization.
 */
export function detectOntologyImportFormat(
  fileName: string,
  content: string,
): OntologyImportFormat {
  const extension = fileName.split('.').pop()?.toLowerCase();
  switch (extension) {
    case 'rdf':
    case 'xml':
      return 'rdfxml';
    case 'owl':
      return looksLikeRdfXml(content) ? 'rdfxml' : 'turtle';
    case 'nt':
      return 'ntriples';
    default:
      return 'turtle';
  }
}
