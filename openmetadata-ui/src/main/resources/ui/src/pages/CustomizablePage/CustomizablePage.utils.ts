/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { AxiosError } from 'axios';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityType } from '../../enums/entity.enum';
import { Document } from '../../generated/entity/docStore/document';
import { Persona } from '../../generated/entity/teams/persona';
import { getDocumentByFQN } from '../../rest/DocStoreAPI';
import { getPersonaByName } from '../../rest/PersonaAPI';

export interface PersonaCustomization {
  persona?: Persona;
  document?: Document;
  error?: AxiosError;
}

/**
 * Loads a persona and its page-layout document. A missing document (404)
 * resolves to a fresh empty one for this persona; any other failure is
 * returned as `error` with no document, so callers never fall back to a
 * document loaded for another persona.
 */
export const fetchPersonaCustomization = async (
  personaFQN: string
): Promise<PersonaCustomization> => {
  const pageLayoutFQN = `${EntityType.PERSONA}.${personaFQN}`;
  const [personaResult, documentResult] = await Promise.allSettled([
    getPersonaByName(personaFQN),
    getDocumentByFQN(pageLayoutFQN),
  ]);

  if (personaResult.status === 'rejected') {
    return { error: personaResult.reason as AxiosError };
  }

  const persona = personaResult.value;

  if (documentResult.status === 'fulfilled') {
    return { persona, document: documentResult.value };
  }

  const error = documentResult.reason as AxiosError;

  if (error.response?.status === ClientErrors.NOT_FOUND) {
    return {
      persona,
      document: {
        name: `${persona.name}-${personaFQN}`,
        fullyQualifiedName: pageLayoutFQN,
        entityType: EntityType.PAGE,
        data: {
          pages: [],
          navigation: null,
        },
      },
    };
  }

  return { persona, error };
};
