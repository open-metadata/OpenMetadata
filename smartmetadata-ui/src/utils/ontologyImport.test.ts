import { describe, expect, it } from 'vitest';
import { detectOntologyImportFormat } from './ontologyImport';

describe('detectOntologyImportFormat (official OntologyImportUtils)', () => {
  it('maps rdf and xml extensions to rdfxml', () => {
    expect(detectOntologyImportFormat('terms.rdf', '')).toBe('rdfxml');
    expect(detectOntologyImportFormat('terms.xml', '')).toBe('rdfxml');
  });

  it('sniffs .owl content: RDF/XML vs Turtle', () => {
    expect(detectOntologyImportFormat('schema.owl', '<?xml version="1.0"?><rdf:RDF></rdf:RDF>')).toBe('rdfxml');
    expect(detectOntologyImportFormat('schema.owl', '@prefix skos: <http://www.w3.org/2004/02/skos/core#> .')).toBe(
      'turtle',
    );
  });

  it('maps .nt to ntriples and defaults unknown extensions to turtle', () => {
    expect(detectOntologyImportFormat('terms.nt', '')).toBe('ntriples');
    expect(detectOntologyImportFormat('terms.ttl', '')).toBe('turtle');
    expect(detectOntologyImportFormat('terms', '')).toBe('turtle');
  });
});
