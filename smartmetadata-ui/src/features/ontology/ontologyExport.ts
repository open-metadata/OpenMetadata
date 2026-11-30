/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type {
  OntologyExportFormat,
  OntologyReleaseExportFormat,
  OntologyReleaseExportOptions,
} from '@/types/ontologyPublication';

/** Official rest/ontologyExport.constants.ts */
export const ONTOLOGY_RELEASE_EXPORT_DEFAULTS = {
  includeBoundAssets: false,
  includeInverses: true,
  shaclGate: false,
} satisfies Required<OntologyReleaseExportOptions>;

const TURTLE_MEDIA_TYPE = 'text/turtle';

export const NATIVE_EXPORT_MEDIA_TYPES: Record<OntologyReleaseExportFormat, string> = {
  csv: 'text/csv',
  jsonld: 'application/ld+json',
  ntriples: 'application/n-triples',
  rdfxml: 'application/rdf+xml',
  skos: TURTLE_MEDIA_TYPE,
  'skos-xl': TURTLE_MEDIA_TYPE,
  turtle: TURTLE_MEDIA_TYPE,
};

export const NATIVE_EXPORT_EXTENSIONS: Record<OntologyReleaseExportFormat, string> = {
  csv: 'csv',
  jsonld: 'jsonld',
  ntriples: 'nt',
  rdfxml: 'rdf',
  skos: 'ttl',
  'skos-xl': 'ttl',
  turtle: 'ttl',
};

export type OntologyReleaseExportCard = 'rdfxml' | 'skos' | 'jsonld' | 'csv';

export const ONTOLOGY_RELEASE_EXPORT_FORMATS = [
  {
    descriptionKey: 'message.ontology-format-owl-description',
    format: 'rdfxml' as const,
    labelKey: 'label.owl-rdf-xml',
  },
  {
    descriptionKey: 'message.ontology-format-skos-description',
    format: 'skos' as const,
    labelKey: 'label.skos-skos-xl',
  },
  {
    descriptionKey: 'message.ontology-format-jsonld-description',
    format: 'jsonld' as const,
    labelKey: 'label.json-ld',
  },
  {
    descriptionKey: 'message.ontology-format-csv-description',
    format: 'csv' as const,
    labelKey: 'label.csv',
  },
];

/** Official OntologyReleaseExportModal.constants resolveExportFormat. */
export const resolveExportFormat = (
  card: OntologyReleaseExportCard,
  skosXl: boolean,
): OntologyReleaseExportFormat => (card === 'skos' && skosXl ? 'skos-xl' : card);

/** Official resolvePreviewFormat: OWL and JSON-LD preview as Turtle. */
export const resolvePreviewFormat = (
  format: OntologyReleaseExportFormat,
): OntologyReleaseExportFormat =>
  format === 'rdfxml' || format === 'jsonld' ? 'turtle' : format;

export const ONTOLOGY_RELEASE_PREVIEW_LIMIT = 1800;

export interface OntologyReleaseExportSelection {
  readonly card: OntologyReleaseExportCard;
  readonly options: Required<OntologyReleaseExportOptions>;
  readonly skosXl: boolean;
}

export type OntologyReleaseExportContentState =
  | { readonly kind: 'empty' }
  | { readonly kind: 'error'; readonly onRetry: () => void }
  | { readonly kind: 'loading' }
  | {
      readonly content?: string;
      readonly isPreviewLoading: boolean;
      readonly kind: 'ready';
    };

export const resolveContentOptions = (selection: OntologyReleaseExportSelection) => ({
  includeBoundAssets: selection.options.includeBoundAssets && selection.card !== 'csv',
  includeInverses: selection.options.includeInverses,
});

export const resolveContentState = ({
  content,
  isActiveReleaseLoading,
  isError,
  isPreviewLoading,
  release,
  retry,
}: {
  readonly content?: string;
  readonly isActiveReleaseLoading: boolean;
  readonly isError: boolean;
  readonly isPreviewLoading: boolean;
  readonly release?: { id?: string } | null;
  readonly retry: () => void;
}): OntologyReleaseExportContentState => {
  if (isActiveReleaseLoading) {
    return { kind: 'loading' };
  }
  if (isError) {
    return { kind: 'error', onRetry: retry };
  }
  return release ? { content, isPreviewLoading, kind: 'ready' } : { kind: 'empty' };
};

const RDF_ROOT_OPEN = /<rdf:RDF\b[^>]*>/i;
const RDF_ROOT_CLOSE = /<\/rdf:RDF\s*>/i;

function getMatchEnd(match: RegExpMatchArray): number | undefined {
  return match.index === undefined ? undefined : match.index + match[0].length;
}

function mergeJsonLd(parts: string[]): string {
  const graph: unknown[] = [];
  let context: unknown;
  parts.forEach((part) => {
    const parsed = JSON.parse(part) as Record<string, unknown>;
    context = context ?? parsed['@context'];
    const nodes = parsed['@graph'];
    if (Array.isArray(nodes)) {
      graph.push(...nodes);
    } else {
      const node = { ...parsed };
      delete node['@context'];
      graph.push(node);
    }
  });
  return JSON.stringify({ '@context': context, '@graph': graph }, null, 2);
}

function mergeRdfXml(parts: string[]): string {
  const openMatch = parts[0].match(RDF_ROOT_OPEN);
  const closeMatch = parts[0].match(RDF_ROOT_CLOSE);
  if (!openMatch || !closeMatch) {
    return parts.join('\n');
  }
  const rootContentStart = getMatchEnd(openMatch);
  if (rootContentStart === undefined) {
    return parts.join('\n');
  }
  const header = parts[0].slice(0, rootContentStart);
  const bodies = parts.map((part) => {
    const open = part.match(RDF_ROOT_OPEN);
    const close = part.match(RDF_ROOT_CLOSE);
    if (!open || !close) {
      return '';
    }
    const bodyStart = getMatchEnd(open);
    return bodyStart === undefined ? '' : part.slice(bodyStart, close.index).trim();
  });
  return `${header}\n${bodies.filter(Boolean).join('\n')}\n</rdf:RDF>`;
}

/**
 * Official mergeOntologyExports (OntologyExplorer/utils/ontologyExportMerge.ts).
 */
export function mergeOntologyExports(parts: string[], format: OntologyExportFormat): string {
  const nonEmpty = parts.map((part) => part.trim()).filter(Boolean);
  if (nonEmpty.length <= 1) {
    return nonEmpty[0] ?? '';
  }
  switch (format) {
    case 'jsonld':
      return mergeJsonLd(nonEmpty);
    case 'rdfxml':
      return mergeRdfXml(nonEmpty);
    case 'turtle':
    case 'ntriples':
    default:
      return nonEmpty.join('\n\n');
  }
}

/** Official Export/ExportUtils downloadFile used by OntologyReleaseExportModal. */
export function downloadFile(content: string, fileName: string, mimeType: string): void {
  const blob = new Blob([content], { type: mimeType });
  const url = globalThis.URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = fileName;
  link.style.display = 'none';
  document.body.appendChild(link);
  link.click();
  link.remove();
  globalThis.URL.revokeObjectURL(url);
}
