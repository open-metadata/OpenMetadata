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

import { queryOptions } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { Document } from '../../../../generated/entity/docStore/document';
import { getDocumentByFQN } from '../../../../rest/DocStoreAPI';
import { getPersonaByName } from '../../../../rest/PersonaAPI';
import { personaDocFqn } from '../../../../rest/queries/docStoreQuery';
import { normalizePersonaDocument } from '../../../../utils/CustomizePage/PersonaPage.utils';
import { prebuiltLayoutFqn } from '../../../discovery/personal-space/Profile/tabs/personas/prebuiltPersona.utils';
import { getEmptyPersonaDocument } from './personaCustomizeApp.utils';

/** The document as stored, or null when there is none; other failures are thrown. */
export const getDocumentIfStored = async (
  fqn: string
): Promise<Document | null> => {
  try {
    return await getDocumentByFQN(fqn);
  } catch (error) {
    if ((error as AxiosError).response?.status === ClientErrors.NOT_FOUND) {
      return null;
    }

    throw error;
  }
};

/**
 * What the visual customize mode starts from: the persona, its layout and the
 * copy it shipped with, if any. Always read fresh, since edits are saved as a
 * patch against this version, and not reread while the mode is open.
 */
export const personaCustomizeQuery = (personaFqn: string) =>
  queryOptions({
    queryKey: ['personaCustomizeApp', personaFqn],
    queryFn: async () => {
      const [persona, shippedDocument] = await Promise.all([
        getPersonaByName(personaFqn, 'userCount'),
        getDocumentIfStored(prebuiltLayoutFqn(personaFqn)),
      ]);
      const document = await getDocumentIfStored(personaDocFqn(persona) ?? '');

      return {
        persona,
        shippedDocument,
        document: document
          ? normalizePersonaDocument(document)
          : getEmptyPersonaDocument(persona),
      };
    },
    enabled: Boolean(personaFqn),
    gcTime: 0,
    refetchOnReconnect: false,
    refetchOnWindowFocus: false,
    retry: false,
    staleTime: Infinity,
  });
