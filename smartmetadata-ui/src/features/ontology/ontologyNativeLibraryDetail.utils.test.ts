import { describe, expect, it, vi } from 'vitest';
import type { OntologyPack } from '@/types/ontology';
import { nativeLibraryOntologyRequest } from './ontologyNativeLibraryDetail.utils';

vi.mock('@/ingestion/uuid', () => ({
  generateUUID: () => '11111111-2222-4333-8444-555555555555',
}));

const PACK: OntologyPack = {
  id: 'fibo',
  name: 'Financial Industry Business Ontology',
  layer: 'L2',
  modules: [],
};

describe('nativeLibraryOntologyRequest', () => {
  it('stamps a UUID name, IRI, namespace, layer, and current user owner', () => {
    expect(nativeLibraryOntologyRequest(PACK, 'user-1')).toEqual({
      name: 'fibo-11111111-2222-4333-8444-555555555555',
      displayName: 'Financial Industry Business Ontology',
      iri: 'urn:openmetadata:ontology:11111111-2222-4333-8444-555555555555',
      namespace: 'urn:openmetadata:ontology:11111111-2222-4333-8444-555555555555:',
      layer: 'L2',
      owners: [{ id: 'user-1', type: 'user' }],
    });
  });
});
