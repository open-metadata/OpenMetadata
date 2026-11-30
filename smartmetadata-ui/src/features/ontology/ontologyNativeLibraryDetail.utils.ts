/** Official OntologyNativeLibraryDetail.utils: native library create request. */

import { generateUUID } from '@/ingestion/uuid';
import type { CreateOntologyRequest, OntologyPack } from '@/types/ontology';
import { getOwnersOrCurrentUser } from '@/features/ontology/ontologyNativeImport.utils';

export const nativeLibraryOntologyRequest = (
  pack: OntologyPack,
  userId: string,
): CreateOntologyRequest => {
  const id = generateUUID();
  const packId = pack.id || 'ontology';

  return {
    name: `${packId}-${id}`,
    displayName: pack.name,
    iri: `urn:openmetadata:ontology:${id}`,
    namespace: `urn:openmetadata:ontology:${id}:`,
    layer: pack.layer,
    owners: getOwnersOrCurrentUser([], userId),
  };
};
